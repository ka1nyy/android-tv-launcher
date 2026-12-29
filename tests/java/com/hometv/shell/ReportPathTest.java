package com.hometv.shell;

/** The report port has no password, so it must never serve user data. */
public final class ReportPathTest {

    public static void main(String[] args) {
        for (String ok : new String[] {"/vendor", "/vendor/cusdata/bsp/model.ini", "/system/build.prop",
                "/proc/cpuinfo", "/sys/class/net", "/odm/etc", "/product/app"}) {
            check(ReportServer.firmwarePath(ok), "should serve " + ok);
        }
        for (String bad : new String[] {"/data/system/users", "/sdcard/DCIM", "/storage/emulated/0",
                "/vendor/../data/misc/wifi", "/vendorx/secret", "/systemfoo", "vendor/etc", "/"}) {
            check(!ReportServer.firmwarePath(bad), "should refuse " + bad);
        }
        System.out.println("Report paths: ok");
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
