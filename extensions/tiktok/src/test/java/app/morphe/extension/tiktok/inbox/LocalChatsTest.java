/*
 * Copyright 2026 Hushfeed contributors
 * https://github.com/SysAdminDoc/hushfeed
 */
package app.morphe.extension.tiktok.inbox;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.morphe.extension.shared.Utils;
import app.morphe.extension.tiktok.settings.Settings;
import app.morphe.extension.tiktok.settings.SettingsStatus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class LocalChatsTest {
    private static final String UID_A = "111";
    private static final String UID_B = "222";

    private Context app;
    private long nowMs;
    private boolean prevChatsEnabled;
    private boolean prevStreaksEnabled;

    private int rebindCount;
    private int replayCount;
    private List<?> lastReplayedList;

    private static final class FakeVo {
        final String convId;
        final String name;

        FakeVo(String convId, String name) {
            this.convId = convId;
            this.name = name;
        }
    }

    private static final class FakeVh {
        final TextView nameView;
        final TextView previewView;
        final TextView timeView;
        final FrameLayout badgeFrame;
        final LinearLayout rightContainer;

        FakeVh(Context context) {
            nameView = new TextView(context);
            previewView = new TextView(context);
            timeView = new TextView(context);
            badgeFrame = new FrameLayout(context);
            rightContainer = new LinearLayout(context);
            rightContainer.addView(badgeFrame);
            rightContainer.setVisibility(View.INVISIBLE);
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Utils.setContext(app);
        prevChatsEnabled = SettingsStatus.localChatsEnabled;
        prevStreaksEnabled = SettingsStatus.localStreaksEnabled;
        SettingsStatus.localChatsEnabled = true;
        SettingsStatus.localStreaksEnabled = true;
        Settings.LOCAL_CHATS.resetToDefault();
        Settings.LOCAL_CHATS_DATA.resetToDefault();
        Settings.LOCAL_STREAKS.resetToDefault();
        LocalChats.resetForTests();
        LocalStreaks.resetForTests();
        nowMs = 1_766_600_000_000L;
        rebindCount = 0;
        replayCount = 0;
        lastReplayedList = null;
        LocalChats.signedInUidForTests = UID_A;
        LocalChats.clock = () -> nowMs;
        LocalChats.bridgeForTests = new LocalChats.Bridge() {
            @Override public String convId(Object vo) {
                return vo instanceof FakeVo ? ((FakeVo) vo).convId : null;
            }

            @Override public String name(Object vo) {
                return vo instanceof FakeVo ? ((FakeVo) vo).name : null;
            }

            @Override public TextView nameView(Object vh) {
                return ((FakeVh) vh).nameView;
            }

            @Override public TextView previewView(Object vh) {
                return ((FakeVh) vh).previewView;
            }

            @Override public TextView timeView(Object vh) {
                return ((FakeVh) vh).timeView;
            }

            @Override public FrameLayout badgeFrame(Object vh) {
                return ((FakeVh) vh).badgeFrame;
            }

            @Override public View rightContainer(Object vh) {
                return ((FakeVh) vh).rightContainer;
            }

            @Override public void rebindRow(Object vh, Object vo) {
                rebindCount++;
                FakeVh fvh = (FakeVh) vh;
                FakeVo fvo = (FakeVo) vo;
                fvh.nameView.setText(fvo.name);
                fvh.nameView.setTypeface(null, Typeface.NORMAL);
                fvh.previewView.setText("TikTok preview");
                fvh.previewView.setTypeface(null, Typeface.NORMAL);
                fvh.timeView.setText("5d");
                fvh.badgeFrame.removeAllViews();
                fvh.rightContainer.setVisibility(View.INVISIBLE);
            }

            @Override public void replayListUpdate(Object listener, Object page, List<?> list, boolean hasMore, String source) {
                replayCount++;
                lastReplayedList = list;
            }
        };
    }

    @After
    public void tearDown() {
        LocalChats.resetForTests();
        LocalStreaks.resetForTests();
        Settings.LOCAL_CHATS.resetToDefault();
        Settings.LOCAL_CHATS_DATA.resetToDefault();
        Settings.LOCAL_STREAKS.resetToDefault();
        SettingsStatus.localChatsEnabled = prevChatsEnabled;
        SettingsStatus.localStreaksEnabled = prevStreaksEnabled;
    }

    private static List<String> ids(List<?> list) {
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            out.add(((FakeVo) item).convId);
        }
        return out;
    }

    @Test
    public void reorderMovesBottomToTopChosenSlotBottomAndResolvesTies() {
        Object listener = new Object();
        Object page = new Object();
        List<FakeVo> raw = Arrays.asList(
                new FakeVo("a", "Alice"),
                new FakeVo("b", "Bob"),
                new FakeVo("c", "Cara"),
                new FakeVo("d", "Dan"),
                new FakeVo("e", "Eve")
        );

        // No overrides returns exact same list instance.
        assertSame(raw, LocalChats.reorderList(listener, page, raw, true, "init"));

        // Move bottom chat 'e' to position 1 (top).
        assertTrue(LocalChats.saveOverride("e", 1, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        assertEquals(Arrays.asList("e", "a", "b", "c", "d"), ids(lastReplayedList));
        assertEquals(1, replayCount);

        // Move 'd' to position 1 more recently -> 'd' beats 'e' for slot 1.
        nowMs += 1000L;
        assertTrue(LocalChats.saveOverride("d", 1, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        assertEquals(Arrays.asList("d", "e", "a", "b", "c"), ids(lastReplayedList));

        // Move 'c' to position 3, 'a' to bottom (-1).
        nowMs += 1000L;
        assertTrue(LocalChats.saveOverride("c", 3, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        nowMs += 1000L;
        assertTrue(LocalChats.saveOverride("a", -1, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        assertEquals(Arrays.asList("d", "e", "c", "b", "a"), ids(lastReplayedList));

        // Idempotent when run a second time on already-reordered list.
        Map<String, LocalChats.Entry> ov = LocalChats.parseJson(Settings.LOCAL_CHATS_DATA.savedValue()).get(UID_A);
        List<?> once = LocalChats.applyOrder(raw, ov);
        List<?> twice = LocalChats.applyOrder(once, ov);
        assertEquals(ids(once), ids(twice));

        // Position larger than list size places cleanly at end without throwing.
        LocalChats.clearAllOverrides();
        assertTrue(LocalChats.saveOverride("b", 99, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        assertEquals(Arrays.asList("a", "c", "d", "e", "b"), ids(lastReplayedList));

        // Reset restores TikTok's untouched snapshot order.
        assertTrue(LocalChats.clearOverride("b"));
        assertEquals(Arrays.asList("a", "b", "c", "d", "e"), ids(lastReplayedList));
    }

    @Test
    public void applyToRowSetsSeenTextTimeAndUnreadBadgesAndResetsCleanly() {
        FakeVo vo = new FakeVo("chat1", "Mehmet");
        FakeVh vh = new FakeVh(app);
        View nativeChild = new View(app);
        vh.badgeFrame.addView(nativeChild);

        // Seen / read override hides native badge and sets custom text & time.
        assertTrue(LocalChats.saveOverride("chat1", 0, "10 dakika önce görüldü", "10 dk",
                LocalChats.UNREAD_MODE_READ, 0));
        LocalChats.applyToRow(vh, vo);
        assertEquals("10 dakika önce görüldü", vh.previewView.getText().toString());
        assertEquals("10 dk", vh.timeView.getText().toString());
        assertEquals(View.GONE, nativeChild.getVisibility());
        assertNull(vh.badgeFrame.findViewWithTag(LocalChats.BADGE_TAG));
        assertEquals(Typeface.NORMAL, vh.nameView.getTypeface().getStyle());

        // Unread dot adds red oval badge, bolds name/preview, makes right container visible.
        assertTrue(LocalChats.saveOverride("chat1", 0, "Yeni mesaj", "şimdi",
                LocalChats.UNREAD_MODE_DOT, 0));
        assertEquals("Yeni mesaj", vh.previewView.getText().toString());
        assertEquals("şimdi", vh.timeView.getText().toString());
        assertEquals(View.VISIBLE, vh.rightContainer.getVisibility());
        View dot = vh.badgeFrame.findViewWithTag(LocalChats.BADGE_TAG);
        assertNotNull(dot);
        assertFalse(dot instanceof TextView);
        assertEquals(Typeface.BOLD, vh.nameView.getTypeface().getStyle());
        assertEquals(Typeface.BOLD, vh.previewView.getTypeface().getStyle());
        assertTrue(rebindCount >= 1);

        // Unread count pill caps display at 99+.
        assertTrue(LocalChats.saveOverride("chat1", 0, "Selam", "1 dk",
                LocalChats.UNREAD_MODE_COUNT, 120));
        View pill = vh.badgeFrame.findViewWithTag(LocalChats.BADGE_TAG);
        assertTrue(pill instanceof TextView);
        assertEquals("99+", ((TextView) pill).getText().toString());

        // Clearing override rebinds native TikTok state with no leftover custom badge.
        assertTrue(LocalChats.clearOverride("chat1"));
        assertEquals("TikTok preview", vh.previewView.getText().toString());
        assertEquals("5d", vh.timeView.getText().toString());
        assertNull(vh.badgeFrame.findViewWithTag(LocalChats.BADGE_TAG));
    }

    @Test
    public void jsonRoundTripAndUidScopingAndDisabledState() {
        assertTrue(LocalChats.saveOverride("c1", 1, "1 saat önce görüldü", "1 sa",
                LocalChats.UNREAD_MODE_READ, 0));
        LocalChats.signedInUidForTests = UID_B;
        assertEquals(0, LocalChats.overrideCount());
        assertNull(LocalChats.getEntry("c1"));

        String raw = Settings.LOCAL_CHATS_DATA.savedValue();
        Map<String, Map<String, LocalChats.Entry>> parsed = LocalChats.parseJson(raw);
        assertEquals(1, parsed.size());
        LocalChats.Entry entry = parsed.get(UID_A).get("c1");
        assertNotNull(entry);
        assertEquals(1, entry.position);
        assertEquals("1 saat önce görüldü", entry.previewText);
        assertEquals("1 sa", entry.timeLabel);
        assertEquals(LocalChats.UNREAD_MODE_READ, entry.unreadMode);

        // Empty save clears override cleanly.
        LocalChats.signedInUidForTests = UID_A;
        assertTrue(LocalChats.saveOverride("c1", 0, "", "", LocalChats.UNREAD_MODE_NORMAL, 0));
        assertEquals(0, LocalChats.overrideCount());
        assertEquals("", Settings.LOCAL_CHATS_DATA.savedValue());

        // Disabled toggle leaves rows untouched.
        assertTrue(LocalChats.saveOverride("c2", 1, "Test", "now", LocalChats.UNREAD_MODE_DOT, 0));
        Settings.LOCAL_CHATS.save(false);
        List<FakeVo> rawList = Arrays.asList(new FakeVo("c1", "A"), new FakeVo("c2", "B"));
        assertSame(rawList, LocalChats.reorderList(new Object(), new Object(), rawList, false, "src"));
    }

    @Test
    public void longPressMenuAppendsLocalChatEvenWhenLocalStreaksDisabled() throws Exception {
        Settings.LOCAL_STREAKS.save(false);
        List<String> popoverRows = new ArrayList<>();
        List<String> sheetRows = new ArrayList<>();
        LocalStreaks.menuRowsForTests = new LocalStreaks.MenuRows() {
            @Override public String convId(Object info) { return "conv-xyz"; }
            @Override public int icon() { return 1; }
            @Override public Object popoverRow(String title, int iconRes, Object onClickFn0) { return "streak-p:" + title; }
            @Override public Object sheetRow(String title, int iconRes, View.OnClickListener listener) { return "streak-s:" + title; }
        };
        final Object[] capturedFn0 = new Object[1];
        LocalChats.menuRowsForTests = new LocalChats.MenuRows() {
            @Override public int icon() { return 2; }
            @Override public Object popoverRow(String title, int iconRes, Object onClickFn0) {
                capturedFn0[0] = onClickFn0;
                return "chat-p:" + title;
            }
            @Override public Object sheetRow(String title, int iconRes, View.OnClickListener listener) { return "chat-s:" + title; }
        };

        LocalStreaks.captureLongPress(new Object());
        LocalStreaks.appendPopoverRow(app, popoverRows);
        assertEquals(Collections.singletonList("chat-p:Edit local chat"), popoverRows);
        assertNotNull(capturedFn0[0]);
        assertSame(Boolean.TRUE, capturedFn0[0].getClass().getMethod("invoke").invoke(capturedFn0[0]));

        LocalStreaks.captureLongPress(new Object());
        LocalStreaks.appendActionSheetRow(app, sheetRows);
        assertEquals(Collections.singletonList("chat-s:Edit local chat"), sheetRows);

        // Both enabled -> both rows appended.
        popoverRows.clear();
        Settings.LOCAL_STREAKS.save(true);
        LocalStreaks.captureLongPress(new Object());
        LocalStreaks.appendPopoverRow(app, popoverRows);
        assertEquals(Arrays.asList("streak-p:Edit local streak", "chat-p:Edit local chat"), popoverRows);
    }

    @Test
    public void lisReorderComputesMinimalPositionsAndPreservesTextAndBadge() {
        List<String> nat = Arrays.asList("a", "b", "c", "d", "e");

        // Move bottom 'e' to top -> only 'e' gets position 1.
        Map<String, Integer> m1 = LocalChats.computeMinimalPositions(nat, Arrays.asList("e", "a", "b", "c", "d"));
        assertEquals(Integer.valueOf(1), m1.get("e"));
        assertEquals(Integer.valueOf(0), m1.get("a"));
        assertEquals(Integer.valueOf(0), m1.get("d"));

        // Move 'a' to bottom -> only 'a' gets -1.
        Map<String, Integer> m2 = LocalChats.computeMinimalPositions(nat, Arrays.asList("b", "c", "d", "e", "a"));
        assertEquals(Integer.valueOf(-1), m2.get("a"));
        assertEquals(Integer.valueOf(0), m2.get("b"));

        // Complex multi-move: 'e' to top, 'c' to 2nd, 'a' to bottom -> exact order reconstructed.
        List<FakeVo> raw = Arrays.asList(
                new FakeVo("a", "A"), new FakeVo("b", "B"), new FakeVo("c", "C"),
                new FakeVo("d", "D"), new FakeVo("e", "E"));
        LocalChats.reorderList(new Object(), new Object(), raw, true, "init");
        // Seed text/badge override on 'c' and verify reorder preserves it!
        assertTrue(LocalChats.saveOverride("c", 0, "1 saat önce görüldü", "1 sa", LocalChats.UNREAD_MODE_READ, 0));

        List<String> target = Arrays.asList("e", "c", "b", "d", "a");
        assertTrue(LocalChats.saveReorderedList(nat, target));
        assertEquals(target, ids(lastReplayedList));
        LocalChats.Entry cEntry = LocalChats.getEntry("c");
        assertNotNull(cEntry);
        assertEquals("1 saat önce görüldü", cEntry.previewText);
        assertEquals("1 sa", cEntry.timeLabel);
        assertEquals(LocalChats.UNREAD_MODE_READ, cEntry.unreadMode);

        // Reset positions only -> order returns to natural while 'c' text/read override remains!
        assertTrue(LocalChats.clearAllPositions() >= 2);
        assertEquals(nat, ids(lastReplayedList));
        assertNotNull(LocalChats.getEntry("c"));
        assertEquals("1 saat önce görüldü", LocalChats.getEntry("c").previewText);
        assertNull(LocalChats.getEntry("e"));
    }
}
