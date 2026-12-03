package org.telegram.messenger.spidergram;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.SerializedData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;

/** Device-local references and optional encrypted relay metadata, never a copy of the audio bytes. */
public final class SpiderMusic {
    private SpiderMusic() {}

    // Local album metadata only. Distinct from wire message/draft/attachment contexts.
    private static final byte CONTEXT_PLAYLIST_DOCUMENT = 5;
    private static final int MAX_SNAPSHOT_BYTES = 32 * 1024;

    public static final class Track {
        public final long dialogId;
        public final int messageId;
        public final String relayWire;
        final String sealedDocument;
        /** 0 = old reference, 1 = ordinary chat, 2 = channel. */
        final int peerKind;
        final long accessHash;

        public Track(long dialogId, int messageId) {
            this(dialogId, messageId, "", "", 0, 0);
        }

        private Track(long dialogId, int messageId, String relayWire, String sealedDocument, int peerKind, long accessHash) {
            this.dialogId = dialogId;
            this.messageId = messageId;
            this.relayWire = relayWire;
            this.sealedDocument = sealedDocument;
            this.peerKind = peerKind;
            this.accessHash = accessHash;
        }

        public boolean isRelay() { return !relayWire.isEmpty(); }

        public boolean lacksPeerMetadata() {
            return !isRelay() && dialogId < 0 && (peerKind == 0 || peerKind == 2 && accessHash == 0);
        }


        public int messageIdForAccount(int account) {
            return isRelay() ? SpiderRelay.playlistMessageId(account, dialogId, relayWire) : messageId;
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Track)) return false;
            Track track = (Track) other;
            return dialogId == track.dialogId && (isRelay() ? relayWire.equals(track.relayWire) :
                !track.isRelay() && messageId == track.messageId);
        }

        @Override public int hashCode() {
            return 31 * Long.hashCode(dialogId) + (isRelay() ? relayWire.hashCode() : messageId);
        }
    }

    public static final class Playlist {
        public final String id;
        public String name;
        public final ArrayList<Track> tracks = new ArrayList<>();
        public Playlist(String name) { this(UUID.randomUUID().toString(), name); }
        Playlist(String id, String name) { this.id = id; this.name = name; }
    }

    static SharedPreferences prefs(int account) {
        long self = UserConfig.getInstance(account).getClientUserId();
        if (self == 0) return null;
        return ApplicationLoader.applicationContext.getSharedPreferences("spider_music_" + self, Context.MODE_PRIVATE);
    }

    private static SharedPreferences relayPrefs(long owner) {
        return ApplicationLoader.applicationContext.getSharedPreferences("spider_music_relay_" + owner, Context.MODE_PRIVATE);
    }

    private static String snapshotKey(Track ref) {
        return ref.dialogId + ":" + ref.relayWire;
    }

    static boolean usableAudio(MessageObject message) {
        return message != null && message.isMusic() && message.getDialogId() != 0 && !message.scheduled &&
            !message.isEphemeral() && !message.isHiddenSensitive() && !DialogObject.isEncryptedDialog(message.getDialogId());
    }

    public static boolean canSave(MessageObject message) {
        return usableAudio(message) && (message.getId() > 0 || SpiderRelay.playlistWireId(message) != null);
    }

    public static Track capture(MessageObject message) {
        if (!canSave(message)) return null;
        long dialog = message.getDialogId();
        int account = message.currentAccount;
        boolean channel = message.messageOwner.peer_id != null && message.messageOwner.peer_id.channel_id != 0;
        TLRPC.Chat chat = dialog < 0 ? MessagesController.getInstance(account).getChat(-dialog) : null;
        if (ChatObject.isChannel(chat)) channel = true;
        int kind = channel ? 2 : 1;
        long hash = channel && chat != null ? chat.access_hash : 0;
        if (message.getId() > 0) return new Track(dialog, message.getId(), "", "", kind, hash);

        String wire = SpiderRelay.playlistWireId(message);
        if (wire == null) return null;
        String snapshot = "";
        TLRPC.Document document = message.getDocument();
        SpiderKeys.Key key = SpiderRelay.playlistKey(account, dialog, wire);
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (key != null && owner != 0 && document != null && SpiderMedia.relayObject(document) != null &&
                document.getObjectSize() <= MAX_SNAPSHOT_BYTES) {
            try {
                SerializedData data = new SerializedData();
                data.writeString(wire);
                document.serializeToStream(data);
                byte[] body = data.toByteArray();
                data.cleanup();
                snapshot = SpiderCodec.seal(key.aeadKey, key.keyId, CONTEXT_PLAYLIST_DOCUMENT, dialog, owner, body);
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        return new Track(dialog, message.getId(), wire, snapshot, kind, hash);
    }

    /** A local document-only fallback after a message-cache reset. Never writes a message to the chat. */
    static TLRPC.Message restoreRelayDocument(int account, Track ref, int localId) {
        if (!ref.isRelay() || localId >= 0) return null;
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (owner == 0) return null;
        String snapshot = ref.sealedDocument.isEmpty() ? relayPrefs(owner).getString(snapshotKey(ref), "") : ref.sealedDocument;
        if (snapshot.isEmpty()) return null;
        try {
            SpiderCodec.Envelope envelope = SpiderCodec.parse(snapshot);
            SpiderKeys.Key key = envelope == null ? null : SpiderKeys.byId(envelope.keyId);
            if (key == null || key.dialogId != ref.dialogId) return null;
            byte[] body = SpiderCodec.open(envelope, key.aeadKey, CONTEXT_PLAYLIST_DOCUMENT, ref.dialogId, owner);
            SerializedData data = new SerializedData(body);
            try {
                if (!ref.relayWire.equals(data.readString(true))) return null;
                TLRPC.Document document = TLRPC.Document.TLdeserialize(data, data.readInt32(true), true);
                if (document == null || SpiderMedia.relayObject(document) == null) return null;
                TLRPC.TL_message message = new TLRPC.TL_message();
                message.id = localId;
                message.dialog_id = ref.dialogId;
                if (ref.peerKind == 2 && ref.dialogId < 0) {
                    message.peer_id = new TLRPC.TL_peerChannel();
                    message.peer_id.channel_id = -ref.dialogId;
                } else {
                    message.peer_id = MessagesController.getInstance(account).getPeer(ref.dialogId);
                }
                if (message.peer_id == null) return null;
                message.message = "";
                TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
                media.document = document;
                media.flags |= 1;
                message.media = media;
                message.flags |= TLRPC.MESSAGE_FLAG_HAS_MEDIA;
                message.send_state = MessageObject.MESSAGE_SEND_STATE_SENT;
                return message;
            } finally {
                data.cleanup();
            }
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    public static boolean relayUnavailable(MessageObject track) {
        if (track == null || track.getDocument() == null) return false;
        String object = SpiderMedia.relayObject(track.getDocument());
        if (object == null) return false;
        if (track.mediaExists || track.attachPathExists) return false;
        SpiderMedia.FileKey key = SpiderMedia.forDocument(track.getDocument());
        return key == null || !key.usable() || SpiderRelay.playlistObjectGone(object);
    }

    public static boolean isMuted(MessageObject message) {
        return message != null && message.isMusic()
            && isMuted(message.currentAccount, message.getDialogId(), message.getDocument());
    }

    public static boolean isMuted(int account, long dialogId, TLRPC.Document document) {
        if (dialogId == 0 || document == null || document.id == 0 || !MessageObject.isMusicDocument(document)) return false;
        SharedPreferences p = prefs(account);
        return p != null && p.getBoolean("mute:" + dialogId + ":" + document.id, false);
    }

    public static void setMuted(MessageObject message, boolean muted) {
        SharedPreferences p = prefs(message.currentAccount);
        TLRPC.Document doc = message.getDocument();
        if (p == null || doc == null || doc.id == 0 || message.getDialogId() == 0) return;
        String key = "mute:" + message.getDialogId() + ":" + doc.id;
        SharedPreferences.Editor edit = p.edit();
        if (muted) edit.putBoolean(key, true); else edit.remove(key);
        edit.apply();
    }

    public static ArrayList<Playlist> read(int account) {
        ArrayList<Playlist> result = new ArrayList<>();
        SharedPreferences p = prefs(account);
        if (p == null) return result;
        try {
            JSONArray lists = new JSONArray(p.getString("playlists", "[]"));
            for (int i = 0; i < lists.length(); i++) {
                JSONObject obj = lists.getJSONObject(i);
                Playlist list = new Playlist(obj.getString("id"), obj.getString("name"));
                JSONArray tracks = obj.getJSONArray("tracks");
                for (int j = 0; j < tracks.length(); j++) {
                    JSONArray pair = tracks.getJSONArray(j);
                    list.tracks.add(new Track(pair.getLong(0), pair.getInt(1), pair.optString(2, ""),
                        pair.optString(3, ""), pair.optInt(4), pair.optLong(5)));
                }
                result.add(list);
            }
        } catch (JSONException ignored) {
            // Recover complete lists when a stored entry is malformed.
        }
        return result;
    }

    public static void write(int account, ArrayList<Playlist> lists) {
        SharedPreferences p = prefs(account);
        long owner = UserConfig.getInstance(account).getClientUserId();
        if (p == null || owner == 0) return;
        try {
            JSONArray rows = new JSONArray();
            HashSet<String> kept = new HashSet<>();
            HashMap<String, String> snapshots = new HashMap<>();
            for (Playlist list : lists) {
                JSONArray tracks = new JSONArray();
                for (Track ref : list.tracks) {
                    if (ref.isRelay()) {
                        String key = snapshotKey(ref);
                        kept.add(key);
                        if (!ref.sealedDocument.isEmpty()) snapshots.put(key, ref.sealedDocument);
                    }
                    tracks.put(new JSONArray().put(ref.dialogId).put(ref.messageId)
                        .put(ref.relayWire).put("").put(ref.peerKind).put(ref.accessHash));
                }
                rows.put(new JSONObject().put("id", list.id).put("name", list.name).put("tracks", tracks));
            }
            p.edit().putString("playlists", rows.toString()).apply();
            Utilities.globalQueue.postRunnable(() -> {
                SharedPreferences vault = relayPrefs(owner);
                SharedPreferences.Editor edit = vault.edit();
                for (String key : vault.getAll().keySet()) if (!kept.contains(key)) edit.remove(key);
                for (java.util.Map.Entry<String, String> entry : snapshots.entrySet()) edit.putString(entry.getKey(), entry.getValue());
                edit.apply();
            });
        } catch (JSONException ignored) {
            // Never replace a valid list with partially serialized data.
        }
    }
}
