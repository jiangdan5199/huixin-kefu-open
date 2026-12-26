package com.huixin.outbound.service.call;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;

public class RecordingStorageCleanerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void prunesExpiredAndOverQuotaFilesWhileProtectingActiveRecording() throws Exception {
        File dir = tempFolder.newFolder("recordings");
        long now = 1_700_000_000_000L;

        File expired = writeDummyWav(new File(dir, "call_1.wav"), 100);
        Assert.assertTrue(expired.setLastModified(now - 35L * 24 * 3600 * 1000L));

        File oldOverQuota = writeDummyWav(new File(dir, "call_2.wav"), 300);
        Assert.assertTrue(oldOverQuota.setLastModified(now - 2L * 3600 * 1000L));

        File newestKept = writeDummyWav(new File(dir, "call_3.wav"), 250);
        Assert.assertTrue(newestKept.setLastModified(now - 1000L));

        File activeProtected = writeDummyWav(new File(dir, "call_4.wav"), 200);
        Assert.assertTrue(activeProtected.setLastModified(now - 40L * 24 * 3600 * 1000L));

        java.util.List<String> deletedPaths = new java.util.ArrayList<>();
        int deleted = RecordingStorageCleaner.pruneDirectoryCollecting(
                dir, activeProtected.getAbsolutePath(), now, 30L * 24 * 3600 * 1000L, 500L, deletedPaths);

        Assert.assertEquals(2, deleted);
        Assert.assertEquals(2, deletedPaths.size());
        Assert.assertTrue(deletedPaths.contains(expired.getAbsolutePath()));
        Assert.assertTrue(deletedPaths.contains(oldOverQuota.getAbsolutePath()));
        Assert.assertFalse(expired.exists());
        Assert.assertFalse(oldOverQuota.exists());
        Assert.assertTrue(newestKept.exists());
        Assert.assertTrue(activeProtected.exists());
    }

    private static File writeDummyWav(File file, int bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[bytes]);
        }
        return file;
    }
}
