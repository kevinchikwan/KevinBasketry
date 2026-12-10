package com.basketry.conversation.thread;

/** A thread is OPEN until its merchant resolves it; a buyer's message reopens it. */
public enum ThreadStatus {
    OPEN,
    RESOLVED
}
