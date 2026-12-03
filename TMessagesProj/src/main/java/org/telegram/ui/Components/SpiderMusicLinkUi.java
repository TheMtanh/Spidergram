package org.telegram.ui.Components;

import android.app.Activity;
import android.os.Bundle;
import android.text.TextUtils;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.spidergram.SpiderMusicCatalog;
import org.telegram.messenger.spidergram.SpiderMusicLink;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;

/** Deliberately uses the normal composer; no bot API, background messages, or automatic retries. */
public final class SpiderMusicLinkUi {
    private static final String BOT = "YtbAudioBot";

    private SpiderMusicLinkUi() {}

    public static void addActions(ChatActivity chat, ItemOptions menu, int account, long dialogId, long topicId, String url) {
        Activity activity = chat.getParentActivity();
        if (activity == null || SpiderMusicLink.key(url) == null) return;

        if (SpiderMusicCatalog.source(account) != 0 && SpiderMusicCatalog.source(account) != dialogId) {
            menu.add(R.drawable.msg_search, text(R.string.SpiderLinkFindCatalog), () -> {
                if (SpiderMusicCatalog.get(account).requestLink(dialogId, topicId, url)) {
                    Toast.makeText(activity, text(R.string.SpiderLinkCatalogQueued), Toast.LENGTH_SHORT).show();
                }
            });
        }
        String video = SpiderMusicLink.youtubeBotDraft(url);
        if (video != null) {
            menu.add(R.drawable.msg_addbot, text(R.string.SpiderLinkOpenBot), () ->
                chat.showDialog(new AlertDialog.Builder(activity, chat.getResourceProvider())
                    .setTitle(text(R.string.SpiderLinkOpenBot))
                    .setMessage(text(R.string.SpiderLinkBotDisclosure))
                    .setNegativeButton(text(R.string.Cancel), null)
                    .setPositiveButton(text(R.string.Open), (d, w) -> openDraft(chat, account, video))
                    .create()));
        }
    }

    private static void openDraft(ChatActivity origin, int account, String video) {
        Activity activity = origin.getParentActivity();
        if (activity == null || activity.isFinishing()) return;
        MessagesController controller = MessagesController.getInstance(account);
        // Only a username lookup goes over the network here; the video link is not part of it.
        controller.getUserNameResolver().resolve(BOT, peerId -> {
            if (activity.isFinishing() || origin.isPaused() || origin.getParentActivity() != activity ||
                    origin.getCurrentAccount() != account) return;
            TLRPC.User bot = peerId == null || peerId <= 0 ? null : controller.getUser(peerId);
            if (bot == null || !bot.bot || bot.deleted || !UserObject.hasPublicUsername(bot, BOT)) {
                Toast.makeText(activity, text(R.string.SpiderLinkBotUnavailable), Toast.LENGTH_SHORT).show();
                return;
            }

            TLRPC.DraftMessage saved = MediaDataController.getInstance(account).getDraft(bot.id, 0);
            boolean keepDraft = saved != null && !(saved instanceof TLRPC.TL_draftMessageEmpty);
            if (origin.getDialogId() == bot.id) {
                ChatActivityEnterView composer = origin.getChatActivityEnterView();
                if (composer == null) return;
                if (keepDraft || !TextUtils.isEmpty(composer.getFieldText())) {
                    copyWithoutReplacing(activity, video);
                } else {
                    composer.setFieldText(video);
                }
                return;
            }

            Bundle args = new Bundle();
            args.putLong("user_id", bot.id);
            if (!controller.checkCanOpenChat(args, origin)) return;
            if (keepDraft) {
                copyWithoutReplacing(activity, video);
            } else {
                // Same field argument used by Telegram public username links with a draft.
                args.putString("start_text", video);
            }
            ChatActivity destination = new ChatActivity(args);
            destination.setCurrentAccount(account);
            origin.presentFragment(destination);
        });
    }

    private static void copyWithoutReplacing(Activity activity, String video) {
        AndroidUtilities.addToClipboard(video);
        Toast.makeText(activity, text(R.string.SpiderLinkExistingDraft), Toast.LENGTH_LONG).show();
    }

    private static String text(int id) { return LocaleController.getString(id); }
}
