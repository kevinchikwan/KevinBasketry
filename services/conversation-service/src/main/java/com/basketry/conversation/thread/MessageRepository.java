package com.basketry.conversation.thread;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<Message, Long> {

    /** A thread's messages, oldest first (ix_message_thread_id). */
    List<Message> findByThreadIdOrderByIdAsc(long threadId);
}
