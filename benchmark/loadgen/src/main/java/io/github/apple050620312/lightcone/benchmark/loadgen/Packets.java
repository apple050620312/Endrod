package io.github.apple050620312.lightcone.benchmark.loadgen;

/** Minecraft 26.3（協定 777）用到的封包編號。名稱開頭的 IN 是伺服器送來的，OUT 是送往伺服器的。 */
final class Packets {
    static final int PROTOCOL = 777;

    static final int HANDSHAKE_OUT_INTENTION = 0x00;
    static final int INTENT_LOGIN = 2;

    static final int LOGIN_IN_DISCONNECT = 0x00;
    static final int LOGIN_IN_ENCRYPTION = 0x01;
    static final int LOGIN_IN_FINISHED = 0x02;
    static final int LOGIN_IN_COMPRESSION = 0x03;
    static final int LOGIN_IN_CUSTOM_QUERY = 0x04;
    static final int LOGIN_IN_COOKIE_REQUEST = 0x05;
    static final int LOGIN_IN_COUNT = 6;
    static final int LOGIN_OUT_HELLO = 0x00;
    static final int LOGIN_OUT_CUSTOM_QUERY_ANSWER = 0x02;
    static final int LOGIN_OUT_ACKNOWLEDGED = 0x03;
    static final int LOGIN_OUT_COOKIE_RESPONSE = 0x04;

    static final int CONFIG_IN_COOKIE_REQUEST = 0x00;
    static final int CONFIG_IN_DISCONNECT = 0x02;
    static final int CONFIG_IN_FINISH = 0x03;
    static final int CONFIG_IN_KEEP_ALIVE = 0x04;
    static final int CONFIG_IN_PING = 0x05;
    static final int CONFIG_IN_RESOURCE_PACK_PUSH = 0x09;
    static final int CONFIG_IN_TRANSFER = 0x0c;
    static final int CONFIG_IN_SELECT_KNOWN_PACKS = 0x0f;
    static final int CONFIG_IN_CODE_OF_CONDUCT = 0x14;
    static final int CONFIG_IN_COUNT = 21;
    static final int CONFIG_OUT_CLIENT_INFORMATION = 0x00;
    static final int CONFIG_OUT_COOKIE_RESPONSE = 0x01;
    static final int CONFIG_OUT_FINISH = 0x03;
    static final int CONFIG_OUT_KEEP_ALIVE = 0x04;
    static final int CONFIG_OUT_PONG = 0x05;
    static final int CONFIG_OUT_RESOURCE_PACK = 0x06;
    static final int CONFIG_OUT_SELECT_KNOWN_PACKS = 0x07;
    static final int CONFIG_OUT_ACCEPT_CODE_OF_CONDUCT = 0x09;

    static final int PLAY_IN_CHUNK_BATCH_FINISHED = 0x0b;
    static final int PLAY_IN_COOKIE_REQUEST = 0x15;
    static final int PLAY_IN_DISCONNECT = 0x20;
    static final int PLAY_IN_KEEP_ALIVE = 0x2d;
    static final int PLAY_IN_PING = 0x3e;
    static final int PLAY_IN_PLAYER_POSITION = 0x49;
    static final int PLAY_IN_RESOURCE_PACK_PUSH = 0x52;
    static final int PLAY_IN_RESPAWN = 0x54;
    static final int PLAY_IN_SET_HEALTH = 0x6a;
    static final int PLAY_IN_START_CONFIGURATION = 0x78;
    static final int PLAY_IN_TRANSFER = 0x84;
    static final int PLAY_IN_COUNT = 144;
    static final int PLAY_OUT_ACCEPT_TELEPORTATION = 0x00;
    static final int PLAY_OUT_CHUNK_BATCH_RECEIVED = 0x0b;
    static final int PLAY_OUT_CLIENT_COMMAND = 0x0c;
    static final int PLAY_OUT_CLIENT_TICK_END = 0x0d;
    static final int PLAY_OUT_CONFIGURATION_ACKNOWLEDGED = 0x10;
    static final int PLAY_OUT_COOKIE_RESPONSE = 0x15;
    static final int PLAY_OUT_KEEP_ALIVE = 0x1c;
    static final int PLAY_OUT_MOVE_POS_ROT = 0x1f;
    static final int PLAY_OUT_PLAYER_LOADED = 0x2c;
    static final int PLAY_OUT_PONG = 0x2d;
    static final int PLAY_OUT_RESOURCE_PACK = 0x32;

    static final int RESOURCE_PACK_LOADED = 0;
    static final int RESOURCE_PACK_ACCEPTED = 3;

    private Packets() {}
}
