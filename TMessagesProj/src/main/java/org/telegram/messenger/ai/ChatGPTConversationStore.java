package org.telegram.messenger.ai;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Private, on-device conversation history for the in-app assistant.
 *
 * This database is independent from Telegram's message database and from
 * ChatGPT's hosted conversation history. It stores only messages explicitly
 * submitted to this assistant UI.
 */
public final class ChatGPTConversationStore extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "yaser_assistant_history.db";
    private static final int DATABASE_VERSION = 1;

    private static final String TABLE_CONVERSATIONS = "conversations";
    private static final String TABLE_MESSAGES = "messages";

    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String ROLE_TOOL = "tool";

    public static final class Conversation {
        public final String id;
        public final String title;
        public final long createdAt;
        public final long updatedAt;

        private Conversation(String id, String title, long createdAt, long updatedAt) {
            this.id = id;
            this.title = title;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }
    }

    public static final class Message {
        public final long id;
        public final String conversationId;
        public final String role;
        public final String content;
        public final long createdAt;

        private Message(long id, String conversationId, String role, String content, long createdAt) {
            this.id = id;
            this.conversationId = conversationId;
            this.role = role;
            this.content = content;
            this.createdAt = createdAt;
        }
    }

    public ChatGPTConversationStore(Context context) {
        super(context.getApplicationContext(), DATABASE_NAME, null, DATABASE_VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_CONVERSATIONS + " (" +
                "id TEXT PRIMARY KEY NOT NULL, " +
                "title TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX conversations_updated_idx ON " +
                TABLE_CONVERSATIONS + "(updated_at DESC)");

        db.execSQL("CREATE TABLE " + TABLE_MESSAGES + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "conversation_id TEXT NOT NULL, " +
                "role TEXT NOT NULL CHECK(role IN ('user','assistant','tool')), " +
                "content TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "FOREIGN KEY(conversation_id) REFERENCES " + TABLE_CONVERSATIONS +
                "(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX messages_conversation_idx ON " +
                TABLE_MESSAGES + "(conversation_id, id ASC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Keep explicit migrations here; never drop user conversation history.
    }

    /** Creates an empty local conversation and returns its opaque identifier. */
    public synchronized String createConversation(String title) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("id", id);
        values.put("title", normalizeTitle(title));
        values.put("created_at", now);
        values.put("updated_at", now);
        getWritableDatabase().insertOrThrow(TABLE_CONVERSATIONS, null, values);
        return id;
    }

    /** Appends one explicitly supplied message and updates conversation recency. */
    public synchronized long appendMessage(String conversationId, String role, String content) {
        requireText(conversationId, "conversationId");
        requireText(content, "content");
        if (!ROLE_USER.equals(role) && !ROLE_ASSISTANT.equals(role) && !ROLE_TOOL.equals(role)) {
            throw new IllegalArgumentException("Unsupported message role");
        }

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (!conversationExists(db, conversationId)) {
                throw new IllegalArgumentException("Conversation does not exist");
            }
            long now = System.currentTimeMillis();
            ContentValues message = new ContentValues();
            message.put("conversation_id", conversationId);
            message.put("role", role);
            message.put("content", content);
            message.put("created_at", now);
            long rowId = db.insertOrThrow(TABLE_MESSAGES, null, message);

            ContentValues update = new ContentValues();
            update.put("updated_at", now);
            db.update(TABLE_CONVERSATIONS, update, "id = ?", new String[]{conversationId});
            db.setTransactionSuccessful();
            return rowId;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<Conversation> listConversations(int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        List<Conversation> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query(
                TABLE_CONVERSATIONS,
                new String[]{"id", "title", "created_at", "updated_at"},
                null, null, null, null, "updated_at DESC", Integer.toString(Math.min(limit, 500)))) {
            while (cursor.moveToNext()) {
                result.add(new Conversation(cursor.getString(0), cursor.getString(1),
                        cursor.getLong(2), cursor.getLong(3)));
            }
        }
        return result;
    }

    public synchronized List<Message> getMessages(String conversationId, int limit) {
        requireText(conversationId, "conversationId");
        if (limit <= 0) {
            return Collections.emptyList();
        }
        List<Message> result = new ArrayList<>();
        // Read the newest bounded window, then return it in chronological order.
        try (Cursor cursor = getReadableDatabase().query(
                TABLE_MESSAGES,
                new String[]{"id", "conversation_id", "role", "content", "created_at"},
                "conversation_id = ?", new String[]{conversationId},
                null, null, "id DESC", Integer.toString(Math.min(limit, 2000)))) {
            while (cursor.moveToNext()) {
                result.add(new Message(cursor.getLong(0), cursor.getString(1),
                        cursor.getString(2), cursor.getString(3), cursor.getLong(4)));
            }
        }
        Collections.reverse(result);
        return result;
    }

    public synchronized boolean deleteConversation(String conversationId) {
        requireText(conversationId, "conversationId");
        return getWritableDatabase().delete(TABLE_CONVERSATIONS, "id = ?",
                new String[]{conversationId}) > 0;
    }

    public synchronized void deleteAllHistory() {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE_MESSAGES, null, null);
            db.delete(TABLE_CONVERSATIONS, null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static boolean conversationExists(SQLiteDatabase db, String id) {
        try (Cursor cursor = db.query(TABLE_CONVERSATIONS, new String[]{"id"},
                "id = ?", new String[]{id}, null, null, null, "1")) {
            return cursor.moveToFirst();
        }
    }

    private static String normalizeTitle(String title) {
        if (title == null || title.trim().isEmpty()) {
            return "گفتگوی جدید";
        }
        String normalized = title.trim();
        return normalized.length() > 120 ? normalized.substring(0, 120) : normalized;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
