package io.github.apple050620312.lightcone.benchmark.loadgen;

/** 收到的內容不符合協定，或需要這個用戶端不支援的功能。 */
final class ProtocolException extends Exception {
    ProtocolException(String message) {
        super(message);
    }
}
