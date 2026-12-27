package com.mediaviewer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxVolumesTest {
    private fun dev(path: String, type: String, fstype: String?, mp: String?, parent: String? = null, label: String? = null, rm: Boolean = false, hotplug: Boolean = false, model: String? = null) =
        """{"path":"$path","pkname":${parent?.let { "\"$it\"" } ?: "null"},"label":${label?.let { "\"$it\"" } ?: "null"},"mountpoint":${mp?.let { "\"$it\"" } ?: "null"},
            "rm":$rm,"hotplug":$hotplug,"size":32000000000,"fstype":${fstype?.let { "\"$it\"" } ?: "null"},"type":"$type","model":${model?.let { "\"$it\"" } ?: "null"}}"""

    @Test
    fun partitionsAsDolphinDevices() {
        val json = """{"blockdevices":[
            ${dev("/dev/loop0", "loop", "squashfs", "/snap/core/1")},
            ${dev("/dev/nvme0n1", "disk", null, null, model = "Samsung SSD")},
            ${dev("/dev/nvme0n1p1", "part", "vfat", "/boot/efi", parent = "nvme0n1")},
            ${dev("/dev/nvme0n1p2", "part", "ext4", "/", parent = "nvme0n1")},
            ${dev("/dev/nvme0n1p3", "part", "swap", "[SWAP]", parent = "nvme0n1")},
            ${dev("/dev/nvme0n1p4", "part", "ext4", "/data", parent = "nvme0n1", label = "Data")},
            ${dev("/dev/nvme0n1p5", "part", "ntfs", null, parent = "nvme0n1", label = "Windows")},
            ${dev("/dev/sda", "disk", null, null, rm = true, hotplug = true, model = "  SanDisk Ultra  ")},
            ${dev("/dev/sda1", "part", "exfat", null, parent = "sda")},
            ${dev("/dev/sdb", "disk", null, null, hotplug = true)},
            ${dev("/dev/sdb1", "part", "ext4", "/media/u/Backup", parent = "sdb", label = "Backup")}
        ]}"""
        val vols = LinuxVolumes.volumes(LinuxVolumes.parseLsblk(json)) { 10L to 20L }
        assertEquals(listOf("/data", "/dev/sda1", "/media/u/Backup"), vols.map { it.path })
        val (data, stick, backup) = vols
        assertEquals("Data", data.label)
        assertEquals(false, data.removable)
        assertEquals(false, LinuxVolumes.canUnmount(data))
        // Not mounted: labelled by the drive's model, opened by mounting.
        assertEquals("SanDisk Ultra", stick.label)
        assertEquals(false, stick.mounted)
        assertEquals(false, LinuxVolumes.canUnmount(stick))
        assertEquals(true, backup.ejectable)
        assertEquals(true, LinuxVolumes.canUnmount(backup))
        assertEquals(10L, backup.freeBytes)
    }

    @Test
    fun phonesAndCamerasFromGvfs() {
        assertEquals("SAMSUNG Android R58M12345", LinuxVolumes.phoneLabel("mtp:host=SAMSUNG_Android_R58M12345"))
        assertEquals("Canon Inc. Canon Digital Camera", LinuxVolumes.phoneLabel("gphoto2:host=Canon_Inc._Canon_Digital_Camera"))
        assertEquals("Camera", LinuxVolumes.phoneLabel("gphoto2:host=%5Busb%3A001%2C004%5D"))
        assertNull(LinuxVolumes.phoneLabel("smb-share:server=nas,share=media"))
    }
}
