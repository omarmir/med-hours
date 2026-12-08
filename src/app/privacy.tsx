import { router } from 'expo-router';
import React from 'react';
import { Linking, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';
import { Button, Text, useTheme } from 'react-native-paper';

export default function PrivacyScreen() {
  const theme = useTheme();

  return (
    <SafeAreaView style={[styles.container, { backgroundColor: theme.colors.background }]}>
      <ScrollView contentContainerStyle={styles.content}>
        <View style={styles.header}>
          <Button icon="arrow-left" onPress={() => router.back()}>Back</Button>
          <Text variant="headlineMedium">Privacy policy</Text>
        </View>
        <Text variant="bodySmall">Effective September 24, 2026</Text>
        <Text variant="bodyMedium">
          Med Hours records work dates, times, block types, and timer status on your device. The app
          has no fields for patient names, patient identifiers, or clinical notes. Work patterns may
          still be personal information.
        </Text>
        <Text variant="titleMedium">Optional Google Drive backup</Text>
        <Text variant="bodyMedium">
          If you connect Google Drive, the app uses Google Sign-In to access only its hidden Drive app
          data folder. It shows your Google account name and email so you can identify the connected
          account, and stores the email locally to prevent automatic backups to another account.
          Saved time blocks are uploaded directly from your device to that account and read
          when you restore. Up to ten recent snapshots are kept after a successful upload. Google
          processes this data under its own terms and privacy policy. The developer does not operate
          a backup server or receive your Google access token or time blocks.
        </Text>
        <Text variant="titleMedium">Storage and your choices</Text>
        <Text variant="bodyMedium">
          The app has no advertising or analytics SDKs and does not sell your data. Without Drive
          backup, blocks stay in the local SQLite database. Drive requests use encrypted HTTPS.
          Android&apos;s separate automatic app data backup is disabled. You can edit or delete blocks in
          the app. Uninstalling removes local data. Signing out stops new uploads, although one
          already in progress may finish. Sign-out leaves existing
          Drive snapshots; you can delete hidden app data through Google Drive connected-app
          settings. Google may retain data under its own policies.
        </Text>
        <Text variant="titleMedium">Contact</Text>
        <Text variant="bodyMedium">
          For privacy questions or deletion help, email omarshirazmir@gmail.com. If data practices change,
          this policy will be updated before the change is released.
        </Text>
        <Button onPress={() => void Linking.openURL('mailto:omarshirazmir@gmail.com')}>
          Email privacy contact
        </Button>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1 },
  content: { gap: 16, padding: 20, paddingBottom: 48 },
  header: { gap: 8 },
});
