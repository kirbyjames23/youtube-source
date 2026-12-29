package dev.lavalink.youtube.plugin;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.lavalink.youtube.exceptions.CannotBeLoaded;
import dev.lavalink.youtube.exceptions.ClientInformation;
import dev.lavalink.youtube.exceptions.ClientException;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.clients.WebEmbedded;
import dev.lavalink.youtube.clients.skeleton.Client;
import dev.lavalink.youtube.oauth.OauthClient;
import dev.lavalink.youtube.oauth.OauthConstants;
import dev.lavalink.youtube.oauth.OauthToken;
import dev.lavalink.youtube.plugin.rest.MinimalConfigRequest;
import dev.lavalink.youtube.track.YoutubeAudioTrack;
import dev.lavalink.youtube.track.YoutubePersistentHttpStream;
import dev.lavalink.youtube.track.format.StreamFormat;
import dev.lavalink.youtube.track.format.TrackFormats;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.util.Arrays;
import java.util.List;

@Service
@RestController
public class YoutubeRestHandler {
    private static final Logger log = LoggerFactory.getLogger(YoutubeRestHandler.class);

    private final AudioPlayerManager playerManager;

    public YoutubeRestHandler(AudioPlayerManager playerManager) {
        this.playerManager = playerManager;
    }

    private YoutubeAudioSourceManager getYoutubeSource() {
        YoutubeAudioSourceManager source = playerManager.source(YoutubeAudioSourceManager.class);

        if (source == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST.value(),
                "The YouTube source manager is not registered.", null);
        }

        return source;
    }

    @GetMapping("/youtube/stream/{videoId}")
    public ResponseEntity<StreamingResponseBody> getYoutubeVideoStream(@PathVariable("videoId") String videoId,
                                                                       @RequestParam(name = "itag", required = false) Integer itag,
                                                                       @RequestParam(name = "withClient", required = false) String clientIdentifier,
                                                                       @RequestParam(name = "withMetadata", required = false) boolean includeMetadata) throws IOException {
        YoutubeAudioSourceManager source = getYoutubeSource();
        Throwable lastException = null;

        if (Arrays.stream(source.getClients()).noneMatch(Client::supportsFormatLoading)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST.value(),
                "None of the registered clients supports format loading.", null);
        }

        boolean foundFormats = false;
        boolean forbidden = false;
        AudioTrack metadata = null;

        HttpInterface httpInterface = source.getInterface();

        for (Client client : source.getClients()) {
            log.debug("REST streaming {} attempting to use client {}", videoId, client.getIdentifier());

            if (clientIdentifier != null && !client.getIdentifier().equalsIgnoreCase(clientIdentifier)) {
                log.debug("Client identifier specified but does not match, trying next.");
                continue;
            }

            if (!client.supportsFormatLoading()) {
                continue;
            }

            httpInterface.getContext().setAttribute(OauthConstants.OAUTH_CLIENT_TYPE_CONTEXT_ATTRIBUTE, client.getOauthClient());

            if (includeMetadata && metadata == null) {
                if (client.getOptions().getVideoLoading()) {
                    log.debug("Loading metadata for {} with client {}", videoId, client.getIdentifier());

                    try {
                        AudioItem loaded = client.loadVideo(source, httpInterface, videoId);
                        log.info("Loaded metadata for {} with client {}", videoId, client.getIdentifier());

                        if (loaded instanceof AudioTrack) {
                            metadata = (AudioTrack) loaded;
                        }
                    } catch (Throwable t) {
                        // just log it. Metadata isn't fatal as long as formats can be loaded, it's just nice to have.
                        log.debug("Failed to load metadata with client \"{}\"", client.getIdentifier(), t);
                    }
                }
            }

            log.debug("Loading formats for {} with client {}", videoId, client.getIdentifier());

            TrackFormats formats;

            try {
                formats = client.loadFormats(source, httpInterface, videoId);
            } catch (CannotBeLoaded cbl) {
                IOUtils.closeQuietly(httpInterface);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST.value(),
                    "This video cannot be loaded. Reason: " + cbl.getCause().getMessage(), null);
            }  catch (Throwable t) {
                log.debug("Client \"{}\" threw a non-fatal exception, storing and proceeding...", client.getIdentifier());
                t.addSuppressed(ClientInformation.create(client));
                forbidden |= ClientException.isForbidden(t);
                lastException = t;
                continue;
            }

            if (formats == null || formats.getFormats().isEmpty()) {
                log.debug("No formats found for {}", videoId);
                continue;
            }

            foundFormats = true;
            StreamFormat selectedFormat;
            InputStream httpStream;
            try {
                selectedFormat = itag == null ? formats.getBestFormat() : formats.getFormats().stream()
                    .filter(fmt -> fmt.getItag() == itag).findFirst().orElse(null);
                if (selectedFormat == null) {
                    continue;
                }

                httpStream = openStream(source, httpInterface, client, formats, selectedFormat,
                    metadata == null ? 0 : metadata.getDuration());
            } catch (Exception failure) {
                forbidden |= ClientException.isForbidden(failure);
                lastException = failure;
                log.debug("Cannot open stream for {} with {}", videoId, client.getIdentifier(), failure);
                continue;
            }

            StreamingResponseBody buffer = (os) -> {
              int bytesRead;
              byte[] copy = new byte[1024];

              try (httpStream; httpInterface) {
                  while ((bytesRead = httpStream.read(copy, 0, copy.length)) != -1) {
                      os.write(copy, 0, bytesRead);
                  }
              }
            };

            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(selectedFormat.getType().getMimeType()));
            if (selectedFormat.getContentLength() > 0) {
                builder.contentLength(selectedFormat.getContentLength());
            }

            if (includeMetadata) {
                String extension = selectedFormat.getInfo() != null ? selectedFormat.getInfo().extension : null;

                if (extension != null) {
                    String filename = metadata != null
                        ? String.format("%s - %s [%s].%s", metadata.getInfo().author, metadata.getInfo().title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim(), videoId, extension)
                        : String.format("%s.%s", videoId, extension);

                    builder.header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                            .filename(filename)
                            .build()
                            .toString()
                    );
                }
            }

            return builder.body(buffer);
        }

        IOUtils.closeQuietly(httpInterface);

        if (forbidden) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN.value(),
                "YouTube denied access to the requested stream.", null);
        }
        if (lastException != null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY.value(),
                "No client could open the requested stream.", lastException);
        }
        if (foundFormats && itag != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST.value(),
                "No formats found with the requested itag.", null);
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST.value(),
            "Could not find formats for the requested videoId.", null);
    }

    private static InputStream openStream(YoutubeAudioSourceManager source, HttpInterface httpInterface,
                                          Client client, TrackFormats formats, StreamFormat format,
                                          long durationMs) throws Exception {
        InputStream stream;
        if (format.isSabr()) {
            stream = YoutubeAudioTrack.openSabrStream(source, httpInterface, client, formats, format, durationMs);
        } else {
            URI url = format.getUrl();
            if (client.requirePlayerScript()) {
                URI resolved = source.getCipherManager().resolveFormatUrl(httpInterface, formats.getPlayerScriptUrl(), format);
                url = client.transformPlaybackUri(url, resolved);
            }
            stream = new YoutubePersistentHttpStream(httpInterface, url, format.getContentLength());
        }

        // Validate the first audio bytes before committing the HTTP response.
        try {
            byte[] first = stream.readNBytes(1024);
            if (first.length == 0) {
                throw new IOException("Empty YouTube stream");
            }
            return new SequenceInputStream(new ByteArrayInputStream(first), stream);
        } catch (Exception failure) {
            IOUtils.closeQuietly(stream);
            throw failure;
        }
    }

    @GetMapping("/youtube")
    public List<OauthToken> getYoutubeConfig() {
        return getYoutubeSource().getOauth2Handler().getTokens(OauthClient.TV);
    }

    @GetMapping("/youtube/vr")
    public List<OauthToken> getYoutubeVrConfig() {
        return getYoutubeSource().getOauth2Handler().getTokens(OauthClient.VR);
    }

    @GetMapping("/youtube/oauth/{refreshToken}")
    public String createNewAccessToken(@PathVariable("refreshToken") String refreshToken) {
        // TODO: This probably won't have content type set to JSON anymore as JsonBrowser doesn't extend Map, so have to return
        //       raw JSON string. Need to check this out.
        return getYoutubeSource()
            .getOauth2Handler()
            .createNewAccessToken(new OauthToken(OauthClient.TV, refreshToken))
            .format();
    }

    @GetMapping("/youtube/oauth/vr/{refreshToken}")
    public String createNewVrAccessToken(@PathVariable("refreshToken") String refreshToken) {
        return getYoutubeSource()
            .getOauth2Handler()
            .createNewAccessToken(new OauthToken(OauthClient.VR, refreshToken))
            .format();
    }

    @PostMapping("/youtube")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateYoutubeConfig(@RequestBody MinimalConfigRequest config) {
        YoutubeAudioSourceManager source = getYoutubeSource();
        String refreshToken = config.getRefreshToken();

        if (!"x".equals(refreshToken)) {
            source.useOauth2(OauthClient.TV, refreshToken);
            log.debug("Updated YouTube OAuth2 refresh token to \"{}\"", config.getRefreshToken());
        }

        String poToken = config.getPoToken();
        String visitorData = config.getVisitorData();

        if (poToken == null || visitorData == null || (!poToken.isEmpty() && !visitorData.isEmpty())) {
            WebEmbedded.setPoTokenAndVisitorData(poToken, visitorData);
            Web.setPoTokenAndVisitorData(poToken, visitorData);
            log.debug("Updated poToken to \"{}\" and visitorData to \"{}\"", poToken, visitorData);
        }
    }

    @PostMapping("/youtube/vr")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateYoutubeVrConfig(@RequestBody MinimalConfigRequest config) {
        YoutubeAudioSourceManager source = getYoutubeSource();
        String refreshToken = config.getRefreshToken();

        if (!"x".equals(refreshToken)) {
            source.useOauth2(OauthClient.VR, refreshToken);
            log.debug("Updated YouTube Android VR OAuth2 refresh token to \"{}\"", refreshToken);
        }
    }

    @PostMapping("/youtube/visitor-data")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateYoutubeVisitorData() throws IOException {
        YoutubeAudioSourceManager source = getYoutubeSource();
        source.updateVisitorId();
    }
}
