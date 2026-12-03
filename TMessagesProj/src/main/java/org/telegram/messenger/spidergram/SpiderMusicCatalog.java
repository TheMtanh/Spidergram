package org.telegram.messenger.spidergram;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.R;
import org.telegram.messenger.StatsController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Resolves chat links locally against a single opt-in Telegram audio catalogue per account. */
public final class SpiderMusicCatalog {
    private static final String CATALOG_PREF = "link_catalog_channel";
    private static final String PLAYLIST_ID = "spider-link-library";
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PAGES = 4;
    private static final int MAX_PENDING = 48;
    private static final long FILE_LIMIT = 24 * 1024 * 1024;
    private static final long FRESH_MS = 10 * 60 * 1000;
    private static final long REQUEST_TIMEOUT_MS = 20 * 1000;
    private static final SpiderMusicCatalog[] INSTANCES = new SpiderMusicCatalog[UserConfig.MAX_ACCOUNT_COUNT];

    private final int account;
    private long userId;
    private long channel;
    private final Map<String, MessageObject> index = new HashMap<>();
    private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();
    private int guid;
    private int cursor;
    private int pages;
    private long lastRefresh = -FRESH_MS;
    private long lastAttempt = -REQUEST_TIMEOUT_MS;
    private long lastSourceLoad = -REQUEST_TIMEOUT_MS;
    private long budgetFrom = -FRESH_MS;
    private int startsInWindow;
    private long bytesInWindow;
    private static final class Pending {
        final long created = SystemClock.elapsedRealtime();
        final LinkedHashSet<Long> dialogs = new LinkedHashSet<>();
        final LinkedHashSet<Long> manualDialogs = new LinkedHashSet<>();
    }

    private final Runnable bufferedPump = this::pump;
    private final Runnable requestTimeout = () -> {
        cancelRequest();
        pages = 0;
    };

    private SpiderMusicCatalog(int account) {
        this.account = account;
    }

    /** Accessed from Telegram's UI-thread notifications and menus. */
    public static SpiderMusicCatalog get(int account) {
        if (INSTANCES[account] == null) INSTANCES[account] = new SpiderMusicCatalog(account);
        return INSTANCES[account];
    }

    public static long source(int account) {
        SharedPreferences p = SpiderMusic.prefs(account);
        return p == null ? 0 : p.getLong(CATALOG_PREF, 0);
    }

    public static boolean canUseSource(int account, long dialogId) {
        if (!DialogObject.isChatDialog(dialogId) || Spidergram.isEncrypted(account, dialogId, 0)) return false;
        TLRPC.Chat chat = MessagesController.getInstance(account).getChat(-dialogId);
        return ChatObject.isChannelAndNotMegaGroup(chat) && !ChatObject.isNotInChat(chat) && !chat.noforwards;
    }

    public static void setSource(int account, long dialogId) {
        SharedPreferences p = SpiderMusic.prefs(account);
        if (p == null || (dialogId != 0 && !canUseSource(account, dialogId))) return;
        p.edit().putLong(CATALOG_PREF, dialogId).apply();
        get(account).syncConfiguration();
    }

    public static boolean enabled(int account, long dialogId) {
        SharedPreferences p = SpiderMusic.prefs(account);
        return p != null && p.getBoolean("link_catalog_in:" + dialogId, false);
    }

    public static void setEnabled(int account, long dialogId, boolean enabled) {
        SharedPreferences p = SpiderMusic.prefs(account);
        if (p == null || dialogId == 0 || DialogObject.isEncryptedDialog(dialogId)) return;
        p.edit().putBoolean("link_catalog_in:" + dialogId, enabled).apply();
        get(account).pump();
    }

    private boolean syncConfiguration() {
        long self = UserConfig.getInstance(account).getClientUserId();
        long source = source(account);
        if (userId != self || channel != source) {
            cancelRequest();
            pending.clear();
            index.clear();
            AndroidUtilities.cancelRunOnUIThread(bufferedPump);
            lastRefresh = -FRESH_MS;
            lastAttempt = -REQUEST_TIMEOUT_MS;
            lastSourceLoad = -REQUEST_TIMEOUT_MS;
            if (userId != self) {
                budgetFrom = -FRESH_MS;
                startsInWindow = 0;
                bytesInWindow = 0;
            }
            userId = self;
            channel = source;
        }
        return DialogObject.isChatDialog(channel) && self != 0;
    }

    private boolean readySource() {
        if (canUseSource(account, channel)) return true;
        MessagesController controller = MessagesController.getInstance(account);
        long now = SystemClock.elapsedRealtime();
        if (controller.getChat(-channel) != null || now - lastSourceLoad < REQUEST_TIMEOUT_MS) return false;
        lastSourceLoad = now;
        long expectedChannel = channel;
        long expectedUser = userId;
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(() -> {
            TLRPC.Chat chat = storage.getChat(-expectedChannel);
            if (chat == null) return;
            AndroidUtilities.runOnUIThread(() -> {
                if (expectedChannel != source(account) || expectedUser != UserConfig.getInstance(account).getClientUserId()) return;
                controller.putChat(chat, true);
                pump();
            });
        });
        return false;
    }

    private void cancelRequest() {
        AndroidUtilities.cancelRunOnUIThread(requestTimeout);
        if (guid != 0) ConnectionsManager.getInstance(account).cancelRequestsForGuid(guid);
        guid = 0;
    }

    private static Set<String> keys(MessageObject message) {
        Set<String> keys = SpiderMusicLink.inText(message.messageOwner.message, 8);
        if (message.messageOwner.entities != null) {
            for (TLRPC.MessageEntity entity : message.messageOwner.entities) {
                if (keys.size() >= 8) break;
                if (entity instanceof TLRPC.TL_messageEntityTextUrl) {
                    String key = SpiderMusicLink.key(((TLRPC.TL_messageEntityTextUrl) entity).url);
                    if (key != null) keys.add(key);
                }
            }
        }
        return keys;
    }

    public void onNewMessages(long dialogId, ArrayList<MessageObject> messages) {
        if (source(account) == 0 && channel == 0) return;
        if (!syncConfiguration() || messages == null) return;
        if (dialogId == channel) {
            if (readySource()) index(messages);
            pump();
            return;
        }
        if (!enabled(account, dialogId) || DialogObject.isEncryptedDialog(dialogId)) return;
        // Never send a chat link, its text, or any of its identifiers to another service or channel.
        for (MessageObject message : messages) {
            if (message == null || message.messageOwner == null || message.getId() <= 0 ||
                    message.scheduled || message.isEphemeral() || message.isHiddenSensitive() ||
                    SpiderMarks.isEncrypted(message.getDialogId(), message.getId()) ||
                    Spidergram.isEncrypted(account, dialogId, message.getTopicId())) continue;
            for (String key : keys(message)) enqueue(key, dialogId, false);
        }
        pump();
    }

    /** Explicit single-link search does not enable automatic downloads for the chat. */
    public boolean requestLink(long dialogId, long topicId, String url) {
        String key = SpiderMusicLink.key(url);
        if (key == null || !syncConfiguration() || dialogId == 0 || DialogObject.isEncryptedDialog(dialogId) ||
                Spidergram.isEncrypted(account, dialogId, topicId)) return false;
        enqueue(key, dialogId, true);
        pump();
        return true;
    }

    private void enqueue(String key, long dialogId, boolean manual) {
        if (!pending.containsKey(key) && pending.size() >= MAX_PENDING) {
            pending.remove(pending.keySet().iterator().next());
        }
        Pending request = pending.computeIfAbsent(key, k -> new Pending());
        if (request.dialogs.size() < 8 || request.dialogs.contains(dialogId)) {
            request.dialogs.add(dialogId);
            if (manual) request.manualDialogs.add(dialogId);
        }
    }

    private void index(ArrayList<MessageObject> tracks) {
        for (MessageObject track : tracks) {
            if (!SpiderMusic.canSave(track) || track.getDialogId() != channel || track.messageOwner.noforwards ||
                    track.isHiddenSensitive() || track.shouldEncryptPhotoOrVideo() ||
                    SpiderMarks.isEncrypted(track.getDialogId(), track.getId()) ||
                    SpiderMedia.forDocument(track.getDocument()) != null) continue;
            for (String key : keys(track)) {
                MessageObject old = index.get(key);
                if (old == null || track.getId() > old.getId()) index.put(key, track);
            }
        }
        // Keep the in-memory catalogue bounded even in busy channels.
        if (index.size() > 2000) {
            index.entrySet().removeIf(entry -> !pending.containsKey(entry.getKey()));
            lastRefresh = -FRESH_MS;
        }
    }

    public void onSourceMessagesDeleted(long channelId, ArrayList<Integer> ids) {
        if (channelId <= 0 || !syncConfiguration() || channel != -channelId || ids == null) return;
        index.entrySet().removeIf(entry -> ids.contains(entry.getValue().getId()));
    }

    public void onMediaPage(long dialogId, int requestGuid, int type, ArrayList<MessageObject> tracks, boolean end) {
        if (guid == 0 || requestGuid != guid || dialogId != channel || type != MediaDataController.MEDIA_MUSIC) return;
        if (!syncConfiguration() || guid != requestGuid || !readySource()) {
            cancelRequest();
            return;
        }
        AndroidUtilities.cancelRunOnUIThread(requestTimeout);
        guid = 0;
        index(tracks);
        resolvePending();
        int nextOffset = 0;
        for (MessageObject track : tracks) {
            int id = track.getId();
            if (id > 0 && (nextOffset == 0 || id < nextOffset)) nextOffset = id;
        }
        if (!end && hasUnresolved() && pages < MAX_PAGES && nextOffset > 0 &&
                (cursor == 0 || nextOffset < cursor) && usableNetwork()) {
            requestPage(nextOffset);
        } else if (end || pages >= MAX_PAGES || nextOffset == 0 || nextOffset == cursor) {
            lastRefresh = SystemClock.elapsedRealtime();
            pending.entrySet().removeIf(entry -> !index.containsKey(entry.getKey()));
        }
    }

    private boolean usableNetwork() {
        return ApplicationLoader.isConnectedToWiFi()
            && ApplicationLoader.getAutodownloadNetworkType() == StatsController.TYPE_WIFI
            && ConnectionsManager.getInstance(account).getConnectionState() == ConnectionsManager.ConnectionStateConnected;
    }

    public static void onNetworkChanged() {
        for (SpiderMusicCatalog catalog : INSTANCES) {
            if (catalog != null && !catalog.pending.isEmpty()) catalog.pump();
        }
    }

    private boolean hasUnresolved() {
        for (String key : pending.keySet()) if (!index.containsKey(key)) return true;
        return false;
    }

    public void pump() {
        if (!syncConfiguration() || pending.isEmpty() || !usableNetwork() || !readySource()) return;
        resolvePending();
        long now = SystemClock.elapsedRealtime();
        if (guid != 0 || !hasUnresolved()) return;
        if (now - lastRefresh < FRESH_MS) {
            pending.entrySet().removeIf(entry -> !index.containsKey(entry.getKey()));
        } else if (now - lastAttempt < REQUEST_TIMEOUT_MS) {
            schedulePump(REQUEST_TIMEOUT_MS - (now - lastAttempt));
        } else {
            lastAttempt = now;
            pages = 0;
            index.clear();
            requestPage(0);
        }
    }

    private void schedulePump(long delay) {
        AndroidUtilities.cancelRunOnUIThread(bufferedPump);
        AndroidUtilities.runOnUIThread(bufferedPump, Math.max(100, delay));
    }

    private void requestPage(int offset) {
        cursor = offset;
        pages++;
        guid = ConnectionsManager.generateClassGuid();
        MediaDataController.getInstance(account).loadMedia(channel, PAGE_SIZE, offset, 0,
            MediaDataController.MEDIA_MUSIC, 0, 0, guid, 0, null, null);
        AndroidUtilities.runOnUIThread(requestTimeout, REQUEST_TIMEOUT_MS);
    }

    private void resolvePending() {
        if (!usableNetwork()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - budgetFrom >= FRESH_MS) {
            budgetFrom = now;
            startsInWindow = 0;
            bytesInWindow = 0;
        }
        boolean rateLimited = false;
        ArrayList<SpiderMusic.Track> matched = new ArrayList<>();
        FileLoader loader = FileLoader.getInstance(account);
        for (Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Pending> entry = it.next();
            Pending request = entry.getValue();
            request.dialogs.removeIf(dialog -> !request.manualDialogs.contains(dialog) && !enabled(account, dialog));
            if (request.dialogs.isEmpty() || now - request.created > 3 * FRESH_MS) { it.remove(); continue; }
            MessageObject track = index.get(entry.getKey());
            if (track == null) continue;
            TLRPC.Document document = track.getDocument();
            if (document == null || document.size <= 0 || document.size > FILE_LIMIT || track.messageOwner.noforwards || SpiderMusic.isMuted(track)) {
                it.remove();
                continue;
            }
            boolean allowed = false;
            for (long dialog : request.dialogs) {
                if (!SpiderMusic.isMuted(account, dialog, document)) { allowed = true; break; }
            }
            if (!allowed) { it.remove(); continue; }

            String attachment = track.messageOwner.attachPath;
            boolean local = (!TextUtils.isEmpty(attachment) && new File(attachment).exists()) ||
                loader.getPathToMessage(track.messageOwner).exists();
            if (!local && !loader.isLoadingFile(track.getFileName())) {
                if (startsInWindow >= 3 || bytesInWindow + document.size > 48L * 1024 * 1024) {
                    rateLimited = true;
                    continue;
                }
                loader.loadFile(document, track, FileLoader.PRIORITY_LOW, 0);
                startsInWindow++;
                bytesInWindow += document.size;
            }
            SpiderMusic.Track ref = SpiderMusic.capture(track);
            if (ref != null) matched.add(ref);
            it.remove();
        }
        if (!matched.isEmpty()) remember(matched);
        if (rateLimited) schedulePump(FRESH_MS - (now - budgetFrom));
    }

    private void remember(ArrayList<SpiderMusic.Track> tracks) {
        ArrayList<SpiderMusic.Playlist> lists = SpiderMusic.read(account);
        SpiderMusic.Playlist target = null;
        for (SpiderMusic.Playlist list : lists) {
            if (PLAYLIST_ID.equals(list.id)) { target = list; break; }
        }
        if (target == null) {
            target = new SpiderMusic.Playlist(PLAYLIST_ID, LocaleController.getString(R.string.SpiderCatalogPlaylist));
            lists.add(target);
        }
        boolean changed = false;
        for (SpiderMusic.Track track : tracks) {
            if (!target.tracks.contains(track)) {
                target.tracks.add(0, track);
                changed = true;
            }
        }
        while (target.tracks.size() > 250) target.tracks.remove(target.tracks.size() - 1);
        if (changed) SpiderMusic.write(account, lists);
    }
}
