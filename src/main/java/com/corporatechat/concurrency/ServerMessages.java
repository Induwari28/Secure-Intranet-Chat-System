package com.corporatechat.concurrency;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;

/** Server-originated messages. MessageType has no SYSTEM value, so notices are broadcasts from "SERVER". */
public final class ServerMessages {
    public static final String SERVER = "SERVER";
    private ServerMessages() {}

    /** Informational line shown to everyone (joined/left/shutdown/admin announcements). */
    public static MessageDto notice(String text) {
        return new MessageDto(MessageType.CHAT_BROADCAST, SERVER, null, text);
    }

    /** Error addressed to one user. */
    public static MessageDto error(String to, String text) {
        return new MessageDto(MessageType.ERROR, SERVER, to, text);
    }
}
