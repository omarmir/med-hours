import {
  BackupSnapshot,
  createBackupSnapshot,
  fingerprintBackupSnapshot,
} from '@/domain/backup';
import { TimeBlock } from '@/domain/time';
import { BackupState } from '@/storage/database';
import { DriveBackupClient, DriveBackupFile } from '@/storage/google-drive-backup';

export const AUTO_BACKUP_DEBOUNCE_MS = 5_000;
export const MAX_BACKUP_FILES = 10;

export type BackupRepository = {
  listBlocks: () => Promise<TimeBlock[]>;
  getDatabaseUserVersion: () => Promise<number>;
  getBackupState: () => Promise<BackupState>;
  updateBackupState: (state: Partial<Omit<BackupState, 'updatedAt'>>) => Promise<void>;
  replaceBlocksFromBackup: (
    blocks: BackupSnapshot['blocks'], fingerprint: string, accountEmail: string,
  ) => Promise<void>;
};

export type BackupRuntimeStatus =
  | 'idle'
  | 'scheduled'
  | 'uploading'
  | 'success'
  | 'error'
  | 'restored';

export type BackupStatusSnapshot = {
  status: BackupRuntimeStatus;
  backupState: BackupState | null;
  files: DriveBackupFile[];
  isConnected: boolean;
  userEmail: string | null;
  userName: string | null;
  error: string | null;
};

export type BackupRestorePreview = {
  file: DriveBackupFile;
  snapshot: BackupSnapshot;
  fingerprint: string;
};

type TimerHandle = ReturnType<typeof setTimeout>;

type TimerApi = {
  setTimeout: (callback: () => void, delayMs: number) => TimerHandle;
  clearTimeout: (handle: TimerHandle) => void;
};

type BackupAppMetadata = {
  appName: string;
  appVersion?: string;
};

const defaultTimerApi: TimerApi = {
  setTimeout: (callback, delayMs) => setTimeout(callback, delayMs),
  clearTimeout: (handle) => clearTimeout(handle),
};

export class BackupManager {
  private timer: TimerHandle | null = null;
  private uploading = false;
  private pendingAfterUpload = false;
  private status: BackupRuntimeStatus = 'idle';
  private backupState: BackupState | null = null;
  private files: DriveBackupFile[] = [];
  private isConnected = false;
  private autoBackupAllowed = false;
  private userEmail: string | null = null;
  private userName: string | null = null;
  private error: string | null = null;

  constructor(
    private readonly repository: BackupRepository,
    private readonly client: DriveBackupClient,
    private readonly notify: (status: BackupStatusSnapshot) => void,
    private readonly timers: TimerApi = defaultTimerApi,
    private readonly app: BackupAppMetadata = { appName: 'Med Hours' },
  ) {}

  async initialize() {
    this.backupState = await this.repository.getBackupState();
    let filesLoaded = false;

    try {
      const user = await this.client.getCurrentUser();
      this.isConnected = Boolean(user);
      this.userEmail = user?.email ?? null;
      this.userName = user?.name ?? null;

      if (user) {
        await this.refreshFiles(false);
        filesLoaded = true;
      }
    } catch (error) {
      this.error = error instanceof Error ? error.message : 'Google Drive status could not be loaded.';
    }

    this.status = this.backupState?.status ?? 'idle';
    this.emit();

    if (this.isConnected && filesLoaded) {
      await this.authorizeAutomaticBackups();
      await this.scheduleIfNeeded();
      this.emit();
    }
    if (this.status === 'uploading') {
      this.status = 'idle';
      await this.repository.updateBackupState({ status: 'idle' });
      this.backupState = await this.repository.getBackupState();
      this.emit();
    }
  }

  async connect() {
    this.cancelTimer();
    this.autoBackupAllowed = false;
    const user = await this.client.connect();
    this.isConnected = Boolean(user);
    this.userEmail = user?.email ?? null;
    this.userName = user?.name ?? null;
    this.error = null;
    await this.refreshFiles(false);
    await this.authorizeAutomaticBackups();
    this.emit();
    await this.scheduleIfNeeded();
  }

  async signOut() {
    this.cancelTimer();
    await this.client.signOut();
    this.isConnected = false;
    this.autoBackupAllowed = false;
    this.userEmail = null;
    this.userName = null;
    this.files = [];
    this.status = 'idle';
    this.error = null;
    this.emit();
  }

  queueAutoBackup() {
    if (!this.isConnected || !this.autoBackupAllowed) {
      return;
    }

    if (this.uploading) {
      this.pendingAfterUpload = true;
      return;
    }

    this.cancelTimer();
    this.status = 'scheduled';
    this.error = null;
    this.emit();
    this.timer = this.timers.setTimeout(() => {
      this.timer = null;
      void this.uploadLatest();
    }, AUTO_BACKUP_DEBOUNCE_MS);
  }

  async backupNow() {
    if (!this.isConnected || !this.userEmail) {
      throw new Error('Connect Google Drive before backing up.');
    }
    await this.assertCurrentAccount();
    this.autoBackupAllowed = true;
    this.cancelTimer();
    await this.uploadLatest();
  }

  async refreshFiles(reconcile = true) {
    if (!this.isConnected) {
      this.files = [];
      this.emit();
      return;
    }

    this.files = await this.client.listBackupFiles();
    this.error = null;
    if (reconcile) {
      await this.authorizeAutomaticBackups();
      await this.scheduleIfNeeded();
    }
    this.emit();
  }

  async previewRestore(file: DriveBackupFile): Promise<BackupRestorePreview> {
    const snapshot = await this.client.downloadSnapshot(file.id);
    return {
      file,
      snapshot,
      fingerprint: fingerprintBackupSnapshot(snapshot),
    };
  }

  async restore(preview: BackupRestorePreview) {
    if (!this.isConnected || !this.userEmail) {
      throw new Error('Connect Google Drive before restoring.');
    }
    const accountEmail = await this.assertCurrentAccount();
    await this.repository.replaceBlocksFromBackup(
      preview.snapshot.blocks, preview.fingerprint, accountEmail,
    );
    this.backupState = await this.repository.getBackupState();
    this.autoBackupAllowed = true;
    this.status = 'restored';
    this.error = null;
    this.emit();
    this.queueAutoBackup();
  }

  getSnapshot(): BackupStatusSnapshot {
    return {
      status: this.status,
      backupState: this.backupState,
      files: this.files,
      isConnected: this.isConnected,
      userEmail: this.userEmail,
      userName: this.userName,
      error: this.error,
    };
  }

  dispose() {
    this.cancelTimer();
  }

  private async authorizeAutomaticBackups() {
    const email = this.userEmail?.toLowerCase();
    if (!email) {
      this.autoBackupAllowed = false;
      return;
    }

    if (this.backupState?.accountEmail === email) {
      this.autoBackupAllowed = true;
      return;
    }

    const savedFileIsHere = Boolean(this.backupState?.lastSuccessfulFileId &&
      this.files.some((file) => file.id === this.backupState?.lastSuccessfulFileId));
    if (!this.backupState?.accountEmail && savedFileIsHere) {
      await this.repository.updateBackupState({ accountEmail: email });
      this.backupState = await this.repository.getBackupState();
      this.autoBackupAllowed = true;
      return;
    }

    this.autoBackupAllowed = !this.backupState?.accountEmail &&
      !this.backupState?.lastSuccessfulFingerprint && this.files.length === 0;
  }

  private async scheduleIfNeeded() {
    if (!this.autoBackupAllowed) {
      return;
    }
    const snapshot = await this.createSnapshot();
    if (this.files.length === 0 ||
        fingerprintBackupSnapshot(snapshot) !== this.backupState?.lastSuccessfulFingerprint ||
        !this.files.some((file) => file.id === this.backupState?.lastSuccessfulFileId)) {
      this.queueAutoBackup();
    }
  }

  private async assertCurrentAccount() {
    const currentUser = await this.client.getCurrentUser();
    if (!currentUser?.email || currentUser.email.toLowerCase() !== this.userEmail?.toLowerCase()) {
      throw new Error('Google Drive account changed. Reconnect from the Backup screen.');
    }
    return currentUser.email.toLowerCase();
  }

  private async uploadLatest() {
    if (!this.isConnected || !this.autoBackupAllowed) {
      return;
    }
    if (this.uploading) {
      this.pendingAfterUpload = true;
      return;
    }

    this.uploading = true;
    this.status = 'uploading';
    this.error = null;
    const attemptAt = new Date().toISOString();
    await this.repository.updateBackupState({
      status: 'uploading',
      lastAttemptAt: attemptAt,
      lastError: null,
    });
    this.backupState = await this.repository.getBackupState();
    this.emit();

    try {
      const accountEmail = await this.assertCurrentAccount();
      const snapshot = await this.createSnapshot();
      const fingerprint = fingerprintBackupSnapshot(snapshot);

      if (
        fingerprint === this.backupState?.lastSuccessfulFingerprint &&
        this.files.some((file) => file.id === this.backupState?.lastSuccessfulFileId)
      ) {
        this.status = 'success';
        await this.repository.updateBackupState({
          status: 'success',
          lastError: null,
        });
        this.backupState = await this.repository.getBackupState();
        return;
      }

      const uploadedFile = await this.client.uploadSnapshot(snapshot, accountEmail);
      await this.repository.updateBackupState({
        status: 'success',
        accountEmail,
        lastSuccessfulFingerprint: fingerprint,
        lastSuccessfulAt: snapshot.exportedAt,
        lastSuccessfulFileId: uploadedFile.id,
        lastAttemptAt: attemptAt,
        lastError: null,
      });
      this.backupState = await this.repository.getBackupState();
      this.status = 'success';
      this.files = await this.client.listBackupFiles(accountEmail);
      this.files = await this.pruneOldBackups(this.files, accountEmail);
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Backup failed.';
      this.status = 'error';
      this.error = message;
      await this.repository.updateBackupState({
        status: 'error',
        lastAttemptAt: attemptAt,
        lastError: message,
      });
      this.backupState = await this.repository.getBackupState();
    } finally {
      this.uploading = false;
      this.emit();

      if (this.pendingAfterUpload) {
        this.pendingAfterUpload = false;
        this.queueAutoBackup();
      }
    }
  }

  private async createSnapshot() {
    return createBackupSnapshot({
      appName: this.app.appName,
      appVersion: this.app.appVersion,
      blocks: await this.repository.listBlocks(),
      databaseUserVersion: await this.repository.getDatabaseUserVersion(),
    });
  }

  private async pruneOldBackups(files: DriveBackupFile[], accountEmail: string) {
    const sortedFiles = [...files].sort((first, second) =>
      (second.createdTime ?? second.modifiedTime ?? '').localeCompare(
        first.createdTime ?? first.modifiedTime ?? '',
      ),
    );
    const extraFiles = sortedFiles.slice(MAX_BACKUP_FILES);

    for (const file of extraFiles) {
      await this.client.deleteBackupFile(file.id, accountEmail);
    }

    return sortedFiles.slice(0, MAX_BACKUP_FILES);
  }

  private cancelTimer() {
    if (!this.timer) {
      return;
    }

    this.timers.clearTimeout(this.timer);
    this.timer = null;
  }

  private emit() {
    this.notify(this.getSnapshot());
  }
}
