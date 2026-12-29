package com.mediaviewer.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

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

    @get:Rule val tmp = TemporaryFolder()

    private fun link(at: File, to: File) {
        at.parentFile.mkdirs()
        Files.createSymbolicLink(at.toPath(), to.toPath())
    }

    private fun write(f: File, text: String) {
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    /** A sysfs like the kernel's: a SATA disk with drivetemp, an NVMe drive behind multipath and LUKS, a USB stick. */
    private fun sysfs(): File {
        val sys = tmp.newFolder("sys")
        val scsi = File(sys, "devices/pci0/ata1/host0/target0/0:0:0:0")
        File(scsi, "block/sda/sda1").mkdirs()
        write(File(scsi, "block/sda/sda1/partition"), "1")
        link(File(scsi, "block/sda/device"), scsi)
        link(File(sys, "block/sda"), File(scsi, "block/sda"))
        link(File(sys, "class/block/sda1"), File(scsi, "block/sda/sda1"))
        val sataHw = File(scsi, "hwmon/hwmon1")
        write(File(sataHw, "name"), "drivetemp\n")
        write(File(sataHw, "temp1_input"), "58000\n")
        link(File(sataHw, "device"), scsi)
        link(File(sys, "class/hwmon/hwmon1"), sataHw)

        val ctrl = File(sys, "devices/pci0/nvme/nvme0")
        val subsys = File(sys, "devices/virtual/nvme-subsystem/nvme-subsys0")
        File(subsys, "nvme0n1/nvme0n1p2").mkdirs()
        write(File(subsys, "nvme0n1/nvme0n1p2/partition"), "2")
        link(File(subsys, "nvme0"), ctrl)
        link(File(subsys, "nvme0n1/device"), subsys)
        link(File(sys, "block/nvme0n1"), File(subsys, "nvme0n1"))
        link(File(sys, "class/block/nvme0n1p2"), File(subsys, "nvme0n1/nvme0n1p2"))
        File(sys, "class/block/dm-0/slaves/nvme0n1p2").mkdirs()
        val nvmeHw = File(ctrl, "hwmon2")
        write(File(nvmeHw, "name"), "nvme\n")
        write(File(nvmeHw, "temp1_input"), "45850\n")
        write(File(nvmeHw, "temp1_max"), "81850\n")
        write(File(nvmeHw, "temp1_crit"), "84850\n")
        link(File(nvmeHw, "device"), ctrl)
        link(File(sys, "class/hwmon/hwmon2"), nvmeHw)
        // An unrelated sensor with the same device would not count.
        write(File(sys, "devices/platform/coretemp/hwmon/hwmon0/name"), "coretemp\n")
        link(File(sys, "class/hwmon/hwmon0"), File(sys, "devices/platform/coretemp/hwmon/hwmon0"))

        val usb = File(sys, "devices/pci0/usb1/host6/target6/6:0:0:0")
        File(usb, "block/sdb/sdb1").mkdirs()
        write(File(usb, "block/sdb/sdb1/partition"), "1")
        link(File(usb, "block/sdb/device"), usb)
        link(File(sys, "block/sdb"), File(usb, "block/sdb"))
        link(File(sys, "class/block/sdb1"), File(usb, "block/sdb/sdb1"))
        return sys
    }

    @Test
    fun hwmonTemperaturesOfTheDriveAFolderIsOn() {
        val mounts = tmp.newFile("mounts").apply {
            writeText(
                """
                /dev/dm-0 / ext4 rw,relatime 0 0
                tmpfs /run tmpfs rw 0 0
                /dev/sda1 /media/u/Back\040up ext4 rw 0 0
                /dev/sdb1 /media/u/stick vfat rw 0 0
                """.trimIndent(),
            )
        }
        val thermal = HwmonThermal(sysfs(), mounts)
        val sata = thermal.read("/media/u/Back up")!!
        assertEquals("sda", sata.sensor)
        assertEquals(58f, sata.value)
        // No limit from the drive: the default for SATA.
        assertEquals(55f, sata.limit)
        val nvme = thermal.read("/home/u")!!
        assertEquals("nvme0n1", nvme.sensor)
        assertEquals(45.85f, nvme.value)
        assertEquals(81.85f, nvme.limit)
        assertEquals(76.85f, nvme.warn, 0.01f)
        assertNull(thermal.read("/media/u/stick"))
        assertNull(thermal.read("/run/user"))
    }

    /** One reader on a spinning disk, a USB stick and a tmpfs; more on the NVMe drive. */
    @Test
    fun foldersReadAtOnceByDrive() {
        val mounts = tmp.newFile("mounts").apply {
            writeText(
                """
                /dev/dm-0 / ext4 rw,relatime 0 0
                tmpfs /run tmpfs rw 0 0
                /dev/sda1 /media/u/Back\040up ext4 rw 0 0
                /dev/sdb1 /media/u/stick vfat rw 0 0
                """.trimIndent(),
            )
        }
        val sys = sysfs()
        write(File(sys, "block/sda/queue/rotational"), "1\n")
        write(File(sys, "block/nvme0n1/queue/rotational"), "0\n")
        write(File(sys, "block/sdb/queue/rotational"), "0\n")
        val readers = SysfsReaders(sys, mounts)
        assertEquals(1, readers.of("/media/u/Back up"))
        assertEquals(1, readers.of("/media/u/stick"))
        assertEquals(1, readers.of("/run/user"))
        assertEquals((Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4), readers.of("/home/u"))
    }
}
