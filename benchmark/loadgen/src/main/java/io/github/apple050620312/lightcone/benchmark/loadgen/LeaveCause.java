package io.github.apple050620312.lightcone.benchmark.loadgen;

enum LeaveCause {
    COMMAND("command"),
    KICKED("kicked"),
    CONNECTION_LOST("connection_lost"),
    CLIENT_ERROR("client_error");

    final String id;

    LeaveCause(String id) {
        this.id = id;
    }
}
