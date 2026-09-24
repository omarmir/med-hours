import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { BackupSnapshot } from '@/domain/backup';
import { TimeBlock } from '@/domain/time';
import { AUTO_BACKUP_DEBOUNCE_MS, BackupManager, BackupRepository } from './backup-manager';
import { BackupState } from './database';
import { DriveBackupClient, DriveBackupFile, GoogleDriveUser } from './google-drive-backup';

const block: TimeBlock = {
  id: 1,
  workDate: '2026-05-13',
  startAt: '2026-05-13T13:00:00.000Z',
  endAt: '2026-05-13T13:30:00.000Z',
  durationMinutes: 30,
  blockType: 'direct',
  source: 'manual',
  createdAt: '2026-05-13T13:31:00.000Z',
  updatedAt: '2026-05-13T13:31:00.000Z',
};

function initialBackupState(): BackupState {
  return {
    status: 'idle',
    accountEmail: null,
    lastSuccessfulFingerprint: null,
    lastSuccessfulAt: null,
    lastSuccessfulFileId: null,
    lastAttemptAt: null,
    lastError: null,
    updatedAt: null,
  };
}

class FakeRepository implements BackupRepository {
  blocks = [block];
  state = initialBackupState();
  restored: BackupSnapshot['blocks'] | null = null;

  async listBlocks() {
    return this.blocks;
  }

  async getDatabaseUserVersion() {
    return 5;
  }

  async getBackupState() {
    return this.state;
  }

  async updateBackupState(next: Partial<Omit<BackupState, 'updatedAt'>>) {
    this.state = {
      ...this.state,
      ...next,
      updatedAt: '2026-05-15T10:00:00.000Z',
    };
  }

  async replaceBlocksFromBackup(
    blocks: BackupSnapshot['blocks'], fingerprint: string, accountEmail: string,
  ) {
    this.restored = blocks;
    this.blocks = blocks.map((backupBlock, index) => ({
      ...backupBlock,
      id: index + 1,
      createdAt: backupBlock.createdAt ?? '2026-05-15T10:00:00.000Z',
      updatedAt: backupBlock.updatedAt ?? '2026-05-15T10:00:00.000Z',
    }));
    await this.updateBackupState({
      status: 'restored',
      accountEmail,
      lastSuccessfulFingerprint: fingerprint,
      lastSuccessfulAt: '2026-05-15T10:00:00.000Z',
      lastSuccessfulFileId: null,
      lastError: null,
    });
  }
}

class FakeDriveClient implements DriveBackupClient {
  user: GoogleDriveUser | null = { name: 'Doctor User', email: 'doctor@example.com' };
  files: DriveBackupFile[] = [];
  listError: Error | null = null;
  deletedFileIds: string[] = [];
  uploads: BackupSnapshot[] = [];
  uploadImpl: (snapshot: BackupSnapshot) => Promise<DriveBackupFile> = async () => ({
    id: `file-${this.uploads.length}`,
    name: `backup-${this.uploads.length}.json`,
    createdTime: new Date().toISOString(),
  });

  async connect() {
    return this.user;
  }

  async signOut() {
    this.user = null;
  }

  async getCurrentUser() {
    return this.user;
  }

  async uploadSnapshot(snapshot: BackupSnapshot, expectedAccountEmail: string) {
    if (expectedAccountEmail !== this.user?.email) {
      throw new Error('Google Drive account changed.');
    }
    this.uploads.push(snapshot);
    const file = await this.uploadImpl(snapshot);
    this.files = [file, ...this.files];
    return file;
  }

  async listBackupFiles(expectedAccountEmail?: string) {
    if (this.listError) {
      throw this.listError;
    }
    if (expectedAccountEmail && expectedAccountEmail !== this.user?.email) {
      throw new Error('Google Drive account changed.');
    }
    return this.files;
  }

  async downloadSnapshot() {
    return this.uploads[0];
  }

  async deleteBackupFile(fileId: string, expectedAccountEmail?: string) {
    if (expectedAccountEmail && expectedAccountEmail !== this.user?.email) {
      throw new Error('Google Drive account changed.');
    }
    this.deletedFileIds.push(fileId);
    this.files = this.files.filter((file) => file.id !== fileId);
  }
}

describe('BackupManager', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('debounces automatic backups and resets after repeated changes', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();

    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS - 1);
    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS - 1);

    expect(client.uploads).toHaveLength(0);

    await vi.advanceTimersByTimeAsync(1);

    expect(client.uploads).toHaveLength(1);
  });

  it('lets manual backups bypass the debounce timer', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();

    manager.queueAutoBackup();
    await manager.backupNow();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(1);
  });

  it('schedules one more debounced upload after an in-flight upload sees another change', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const uploadControls: { finish?: () => void } = {};
    client.uploadImpl = async () =>
      new Promise((resolve) => {
        uploadControls.finish = () =>
          resolve({
            id: `file-${client.uploads.length}`,
            name: `backup-${client.uploads.length}.json`,
            createdTime: new Date().toISOString(),
          });
      });
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();

    const firstUpload = manager.backupNow();
    await vi.waitFor(() => expect(client.uploads).toHaveLength(1));

    repository.blocks = [
      {
        ...block,
        id: 2,
        startAt: '2026-05-13T14:00:00.000Z',
        endAt: '2026-05-13T14:30:00.000Z',
      },
    ];
    manager.queueAutoBackup();
    uploadControls.finish?.();
    await firstUpload;
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(2);
  });

  it('records errors and retries on the next queued backup', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    client.uploadImpl = async () => {
      throw new Error('No token');
    };
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();

    await manager.backupNow();

    expect(repository.state.status).toBe('error');
    expect(repository.state.lastError).toBe('No token');

    client.uploadImpl = async () => ({ id: 'file-ok', name: 'ok.json' });
    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(repository.state.status).toBe('success');
    expect(repository.state.lastError).toBeNull();
  });

  it('creates an initial backup when connected Drive has no files', async () => {
    const client = new FakeDriveClient();
    const manager = new BackupManager(new FakeRepository(), client, () => {});

    await manager.initialize();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(1);
  });

  it('recreates a backup if its saved Drive file is missing', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();

    client.files = [];
    await manager.refreshFiles();
    await manager.backupNow();

    expect(client.uploads).toHaveLength(2);
  });

  it('backs up pending changes when the app starts again', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const first = new BackupManager(repository, client, () => {});
    await first.initialize();
    await first.backupNow();
    first.dispose();

    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    const restarted = new BackupManager(repository, client, () => {});
    await restarted.initialize();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(2);
  });

  it('backs up changes made while signed out after reconnecting to the same Drive', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();
    await manager.signOut();

    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    client.user = { name: 'Doctor User', email: 'doctor@example.com' };
    await manager.connect();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(2);
  });

  it('waits for a manual backup when reconnecting to a different Drive account', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();
    await manager.signOut();

    client.user = { name: 'Another User', email: 'another@example.com' };
    client.files = [{ id: 'other-account-file', name: 'backup.json' }];
    await manager.connect();
    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);
    expect(client.uploads).toHaveLength(1);

    await manager.backupNow();
    expect(client.uploads).toHaveLength(2);
  });

  it('does not silently upload prior account data to an empty Drive account', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();
    await manager.signOut();

    client.user = { name: 'Another User', email: 'another@example.com' };
    client.files = [];
    await manager.connect();
    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(1);
  });

  it('recreates a missing file automatically for the same account', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const first = new BackupManager(repository, client, () => {});
    await first.initialize();
    await first.backupNow();
    first.dispose();

    client.files = [];
    const restarted = new BackupManager(repository, client, () => {});
    await restarted.initialize();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(2);
  });

  it('stops an automatic upload if Google Sign-In changes account unexpectedly', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();

    client.user = { name: 'Another User', email: 'another@example.com' };
    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    manager.queueAutoBackup();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(1);
    expect(repository.state.status).toBe('error');
  });

  it('clears a stale uploading status when automatic backup is not authorized', async () => {
    const repository = new FakeRepository();
    repository.state = {
      ...repository.state,
      status: 'uploading',
      accountEmail: 'doctor@example.com',
      lastSuccessfulFingerprint: 'prior-data',
      lastSuccessfulFileId: 'prior-file',
    };
    const client = new FakeDriveClient();
    client.user = { name: 'Another User', email: 'another@example.com' };
    const manager = new BackupManager(repository, client, () => {});

    await manager.initialize();

    expect(manager.getSnapshot().status).toBe('idle');
    expect(repository.state.status).toBe('idle');
  });

  it('does not prune a new account if it changes while an upload finishes', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    const uploadControls: { finish?: () => void } = {};
    client.uploadImpl = async () => new Promise((resolve) => {
      uploadControls.finish = () => resolve({ id: 'old-account-file', name: 'backup.json' });
    });

    const upload = manager.backupNow();
    await vi.waitFor(() => expect(client.uploads).toHaveLength(1));
    client.user = { name: 'Another User', email: 'another@example.com' };
    client.files = Array.from({ length: 11 }, (_, index) => ({
      id: `other-${index}`,
      name: `backup-${index}.json`,
    }));
    uploadControls.finish?.();
    await upload;

    expect(client.deletedFileIds).toHaveLength(0);
  });

  it('keeps the previous successful account after a failed manual switch', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();
    await manager.signOut();

    client.user = { name: 'Another User', email: 'another@example.com' };
    client.files = [];
    client.uploadImpl = async () => { throw new Error('Upload failed'); };
    await manager.connect();
    await manager.backupNow();

    expect(repository.state.accountEmail).toBe('doctor@example.com');
    expect(repository.state.status).toBe('error');
  });

  it('resumes automatic backup after a failed Drive listing is refreshed', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    client.listError = new Error('Offline');
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    expect(manager.getSnapshot().error).toBe('Offline');

    client.listError = null;
    await manager.refreshFiles();
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(1);
  });

  it('publishes a restored older version as the newest Drive snapshot', async () => {
    const repository = new FakeRepository();
    const client = new FakeDriveClient();
    const manager = new BackupManager(repository, client, () => {});
    await manager.initialize();
    await manager.backupNow();

    repository.blocks = [{ ...block, durationMinutes: 15, endAt: '2026-05-13T13:15:00.000Z' }];
    await manager.backupNow();
    const preview = await manager.previewRestore(client.files[1]);
    await manager.restore(preview);
    await vi.advanceTimersByTimeAsync(AUTO_BACKUP_DEBOUNCE_MS);

    expect(client.uploads).toHaveLength(3);
    expect(client.uploads[2].blocks).toEqual(client.uploads[0].blocks);
  });
});
