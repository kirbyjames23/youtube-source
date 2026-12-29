package dev.lavalink.youtube.track;

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.sabr.SabrClientInfo;
import dev.lavalink.youtube.sabr.SabrStream;
import dev.lavalink.youtube.track.format.StreamFormat;
import dev.lavalink.youtube.track.format.TrackFormats;
import org.apache.http.entity.ContentType;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YoutubeAudioTrackTest {
    private final StreamFormat format = new StreamFormat(ContentType.parse("audio/webm; codecs=opus"),
        251, 128000, 1024, 2, null, null, null, null, true, false);
    private final Web client = new Web() {
        @Override
        public SabrClientInfo getSabrClientInfo(HttpInterface httpInterface) {
            return SabrClientInfo.forClient("WEB", "test");
        }
    };

    @Test
    void sabrOnlyFormatOpensWithoutADirectUrl() throws Exception {
        TrackFormats formats = new TrackFormats(Collections.singletonList(format), "",
            "https://example.invalid/audio", "AA==");
        assertTrue(formats.getBestFormat().isSabr());
        try (SabrStream stream = YoutubeAudioTrack.openSabrStream(null, null, client, formats, format, 1000)) {
            assertEquals(0, stream.getPosition());
        }
    }

    @Test
    void missingSabrMetadataReportsAnUnavailableStream() {
        TrackFormats formats = new TrackFormats(Collections.singletonList(format), "");
        assertThrows(FriendlyException.class,
            () -> YoutubeAudioTrack.openSabrStream(null, null, client, formats, format, 1000));
    }
}
