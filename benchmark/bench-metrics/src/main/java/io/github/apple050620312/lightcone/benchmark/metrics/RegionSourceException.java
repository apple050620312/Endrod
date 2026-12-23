package io.github.apple050620312.lightcone.benchmark.metrics;

/** 讀不到 region 資料。 */
public final class RegionSourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RegionSourceException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
