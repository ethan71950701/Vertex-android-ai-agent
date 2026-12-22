package com.phoneai.overlay;

/** 公網通道自己斷掉後，隔多久再開一次。純 Java，可單元測試。 */
final class TunnelRetry {
    private TunnelRetry() { }

    static final long STABLE_MS = 5 * 60_000L;   // 撐過這麼久才算真的連上，次數從頭算
    private static final int[] WAIT_S = {5, 15, 60, 300, 600};
    private static final int MAX_NEVER_UP = 10;

    /** 第 attempt 次重試（從 1 開始）前等幾毫秒；-1＝不再試。everUp＝這次打開後曾經拿到過網址（沒有過多半是設定不對，不要一直試）；limited＝被 Cloudflare 限流。 */
    static long delayMs(int attempt, boolean everUp, boolean limited) {
        if (!everUp && attempt > MAX_NEVER_UP) return -1;
        int s = WAIT_S[Math.min(Math.max(attempt, 1), WAIT_S.length) - 1];
        return (limited ? Math.max(s, 300) : s) * 1000L;
    }
}
