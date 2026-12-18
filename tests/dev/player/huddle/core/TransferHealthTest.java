package dev.player.huddle.core;

public final class TransferHealthTest {
    private static void check(boolean result) {
        if (!result) throw new AssertionError();
    }
    private static boolean poor(int kb, boolean delayed, int size) {
        TransferHealth song = new TransferHealth(0);
        check(!song.poor(24000, false)); // quiet encoder
        for (int i = 0; i <= 8; i++) {
            song.progress(24000 + i * 1000, 4096L + i * kb * 1024L, size);
            if (i < 8) check(!song.poor(24000 + i * 1000, delayed));
        }
        return song.poor(32000, delayed);
    }
    public static void main(String[] args) {
        check(poor(13, false, 3452965));
        check(poor(67, true, 3452965));
        check(!poor(67, false, 3452965));
        check(!poor(702, true, 9000000));
        check(!poor(13, true, 150000));
        TransferHealth song = new TransferHealth(0);
        song.progress(1, 1024, 900000);
        check(song.poor(8001, false));
        song.progress(8002, 900000, 900000);
        check(!song.poor(18000, true));
        TransferHealth.Routes routes = new TransferHealth.Routes();
        check(routes.allowLan(0) && routes.allowDirect(0) && routes.allowInternet(0));
        routes.failed(100, true, false);
        check(!routes.allowLan(200) && routes.allowDirect(200) && !routes.canRecover(200));
        routes.directWorked();
        check(!routes.preferDirect(16000));
        routes.failed(20000, false, false);
        check(routes.preferDirect(20001));
        check(!routes.allowInternet(40000) && routes.canRecover(40000) && !routes.allowLan(40000));
        check(routes.allowLan(90100) && routes.allowInternet(110000));
        check(!routes.preferDirect(110000));
        routes.failed(120000, false, true);
        check(!routes.allowDirect(130000) && routes.allowDirect(165000));
        System.out.println("Transfer speed, stalls, preparation, completion and route cooldowns passed");
    }
}
