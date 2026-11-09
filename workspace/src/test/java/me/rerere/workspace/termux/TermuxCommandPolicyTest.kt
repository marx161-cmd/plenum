package me.rerere.workspace.termux

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TermuxCommandPolicyTest {
    @Test fun allowsOrdinaryCommand() = assertNull(blockedTermuxCommandReason("ls -la ~/plenum"))
    @Test fun blocksSu() = assertNotNull(blockedTermuxCommandReason("su -c id"))
    @Test fun blocksSudoInPipeline() = assertNotNull(blockedTermuxCommandReason("echo x | sudo tee /etc/hosts"))
    @Test fun blocksReboot() = assertNotNull(blockedTermuxCommandReason("sync; reboot"))
    @Test fun blocksBlockDeviceDd() = assertNotNull(blockedTermuxCommandReason("dd if=/dev/zero of=/dev/block/sda bs=1M"))
    @Test fun blocksMkfs() = assertNotNull(blockedTermuxCommandReason("mkfs.ext4 /dev/block/sda1"))
    @Test fun doesNotBlockWordsInsideOtherWords() = assertNull(blockedTermuxCommandReason("grep result file.txt && echo superb"))
}
