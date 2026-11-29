// SPDX-License-Identifier: AGPL-3.0-only
package com.draborneagle.draborntranslate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import kotlin.Unit;

public final class CheckCaptures {
    public static void main(String[] args) {
        var samples = new ArrayList<Float>();
        var converter = new ClipPcmResampler(48_000, sample -> {
            samples.add(sample);
            return Unit.INSTANCE;
        });
        for (int i = 0; i < 12; i++) converter.push(i / 12f);
        require(samples.equals(List.of(0f, .25f, .5f, .75f)), "48 kHz to 16 kHz conversion");

        var subtitle = new ClipText(100, 1800, "Is there any way to pick up the package?", ClipOrigin.SUBTITLE, "Paketi almak mümkün mü?", List.of());
        var wrongAudio = new ClipText(130, 1740, "Can you pick me up near the parking lot?", ClipOrigin.AUDIO, null, List.of());
        var laterSpeech = new ClipText(5000, 6100, "I can hear you now.", ClipOrigin.AUDIO, null, List.of());
        var overlappingAudio = new ClipText(5130, 6200, laterSpeech.getOriginal(), ClipOrigin.AUDIO, null, List.of());
        var phone = new ClipText(90, 3200, "Select the contact", ClipOrigin.SCREEN, "Kişiyi seç", List.of());
        var ordered = ClipTimeline.INSTANCE.combine(List.of(wrongAudio, laterSpeech, overlappingAudio),
            List.of(phone, subtitle), Set.of());
        require(ordered.size() == 3 && ordered.get(2).getEnd() == 6200, "visible subtitle wins, later audio persists");
        require(ClipTimeline.INSTANCE.captionAt(ordered, 500L).equals(subtitle), "subtitle overlay");
        require(ClipTimeline.INSTANCE.captionAt(ordered, 2400L) == null, "screen text stays out of subtitle strip");
        require(ClipTimeline.INSTANCE.captionAt(ordered, 4000L) == null, "gaps do not retain old captions");

        var quality = ClipTextQuality.INSTANCE;
        require(quality.source("Select )  Back o)", ClipOrigin.SCREEN) == null, "control prompts");
        require(quality.source("89 Recommended", ClipOrigin.SCREEN) == null, "numeric glyph noise");
        require(quality.source("All Contacts", ClipOrigin.SUBTITLE) == null, "subtitle area menu noise");
        require(quality.source("All Contacts", ClipOrigin.SCREEN).equals("All Contacts"), "manually selected phone titles");
        require(quality.source("Select the contact", ClipOrigin.SCREEN).equals("Select the contact"), "useful control instruction");
        require(quality.source("Go (if you can)", ClipOrigin.SCREEN).equals("Go (if you can)"), "balanced punctuation");
        require(!quality.sameWords("We have to turn left now.", "We do not have to turn left now."), "negation is preserved");
        var observed = new ArrayList<ClipText>();
        var active = CaptureClipTranscript.INSTANCE.addFrame$app(observed, List.of(), List.of(subtitle, subtitle.copy(
            subtitle.getStart(), subtitle.getEnd(), subtitle.getOriginal(), ClipOrigin.SCREEN, null, List.of())));
        CaptureClipTranscript.INSTANCE.addFrame$app(observed, active, List.of(subtitle.copy(
            1800, 2600, subtitle.getOriginal(), ClipOrigin.SUBTITLE, null, List.of())));
        require(observed.size() == 1 && observed.get(0).getEnd() == 2600, "overlapping areas and repeated frames");

        var crop = new FocusRegion(.52f, .22f, .93f, .91f);
        var onlyPhone = new ClipOptions(Map.of(ClipArea.PHONE, crop), false);
        var saved = ClipOptions.Companion.decode(onlyPhone.encode(7));
        require(saved.getRevision() == 7 && saved.getOptions().equals(onlyPhone), "clip-specific region write/read");
        require(ClipOptions.Companion.decode(null).getOptions().getAreas().keySet().equals(Set.of(ClipArea.SUBTITLE)),
            "quiet automatic area");
        require(!new ClipOptions(Map.of(), false).getUsable(), "no-source guard");
        require(CaptureClipScreenKt.clipTime(65_351L).equals("1:05"), "time label");
        var point = new ClipAnchor(140, new ClipBox(.20f, .25f, .42f, .30f), 0xff121514);
        var shifted = new ClipAnchor(740, new ClipBox(.24f, .28f, .46f, .33f), 0xff171818);
        var moved = new ClipAnchor(1340, new ClipBox(.65f, .62f, .90f, .69f), 0xffe0dfdd);
        var midpoint = ClipGeometry.INSTANCE.at(List.of(point, shifted, moved), 440L);
        require(Math.abs(midpoint.getBox().getLeft() - .22f) < .001f, "lens tracks small text movement");
        require(ClipGeometry.INSTANCE.at(List.of(point, shifted, moved), 840L).equals(shifted) &&
            ClipGeometry.INSTANCE.at(List.of(point, shifted, moved), 1240L).equals(moved), "scene changes do not slide text");
        var lens = phone.copy(90, 3200, phone.getOriginal(), ClipOrigin.SCREEN, phone.getTurkish(),
            List.of(point, shifted, moved));
        var decoded = CaptureClipStore.INSTANCE.decodeCue$app(CaptureClipStore.INSTANCE.encodeCue$app(lens));
        require(decoded.equals(lens), "lens bounds and original background survive cache reload");
        var player = new ClipPlaybackState(false, 17_343, true, 2);
        var full = player.copy(true, player.getPosition(), player.getPlaying(), player.getLanguage());
        require(full.getFullScreen() && full.getPosition() == 17_343 && full.getPlaying() && full.getLanguage() == 2,
            "playback position and language retained across full screen");
        require(ClipSubtitleAppearance.MIN_SIZE == 12 && ClipSubtitleAppearance.MAX_SIZE == 36 &&
            ClipSubtitleColor.values().length == 5, "subtitle appearance controls");
        var bottom = ClipSubtitlePosition.Companion.getBottom();
        require(bottom.moved(40, -45, 160, 180).equals(new ClipSubtitlePosition(.75f, .75f)),
            "subtitle follows a horizontal and vertical drag");
        require(bottom.moved(200, -300, 160, 180).equals(new ClipSubtitlePosition(1f, 0f)),
            "subtitle stays in view");
        require(bottom.moved(10, 10, 0, 0).equals(bottom), "drag before layout");
        require(new ClipSubtitlePosition(Float.NaN, Float.POSITIVE_INFINITY).clamped().equals(bottom),
            "invalid saved position restores the default");
        var clear = new ClipSubtitleAppearance(24, ClipSubtitleColor.YELLOW, ClipBandColor.PURPLE, 0, bottom);
        var tint = clear.copy(24, ClipSubtitleColor.YELLOW, ClipBandColor.PURPLE, 50, bottom);
        require(clear.getBackgroundArgb() >>> 24 == 0 && tint.getBackgroundArgb() == 0x80493264,
            "subtitle background color and transparency");
        require(ClipDisplayMode.BOTH.getSubtitles() && ClipDisplayMode.BOTH.drawsLens(ClipOrigin.SCREEN) &&
            !ClipDisplayMode.BOTH.drawsLens(ClipOrigin.SUBTITLE), "combined mode avoids double captions");
        require(!ClipDisplayMode.LENS.getSubtitles() && ClipDisplayMode.LENS.drawsLens(ClipOrigin.SUBTITLE) &&
            ClipDisplayMode.LENS.drawsLens(ClipOrigin.SCREEN) && !ClipDisplayMode.LENS.drawsLens(ClipOrigin.AUDIO),
            "Lens-only renders positioned subtitle and screen text");
        require(ClipDisplayMode.SUBTITLES.getSubtitles() && !ClipDisplayMode.SUBTITLES.drawsLens(ClipOrigin.SCREEN) &&
            !ClipDisplayMode.OFF.getSubtitles() && !ClipDisplayMode.OFF.drawsLens(ClipOrigin.SUBTITLE),
            "subtitle-only and hidden modes");
        var media = CaptureMediaDeletion.Companion;
        require(media.isMediaItemPath$app("content", "media", "/external/video/media/221") &&
            media.isMediaItemPath$app("content", "media", "/external_primary/images/media/221"),
            "individual gallery videos and photos can be selected for removal");
        require(!media.isMediaItemPath$app("content", "media", "/external/video/media") &&
            !media.isMediaItemPath$app("file", null, "/external/images/media/221") &&
            !media.isMediaItemPath$app("content", "other", "/external/images/media/221"),
            "media collections, files and other providers are excluded from deletion requests");
        System.out.println("Capture, Lens, timeline, subtitle style, display mode and gallery selection checks passed.");
    }

    private static void require(boolean result, String test) {
        if (!result) throw new AssertionError(test);
    }
}
