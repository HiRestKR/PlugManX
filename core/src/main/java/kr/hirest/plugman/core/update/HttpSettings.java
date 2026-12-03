package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.PlugManCore;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;

/**
 * Where the update check asks and how it introduces itself. Tests point the two base addresses at a local server.
 *
 * @param modrinth  base address of the Modrinth API, without a path
 * @param hangar    base address of the Hangar site, without a path
 * @param timeout   for connecting and for each request
 * @param userAgent sent with every request; the services want a unique one
 */
public record HttpSettings(URI modrinth, URI hangar, Duration timeout, String userAgent) {
    public static final Duration TIMEOUT = Duration.ofSeconds(10);

    public HttpSettings {
        Objects.requireNonNull(modrinth, "modrinth");
        Objects.requireNonNull(hangar, "hangar");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(userAgent, "userAgent");
    }

    /**
     * The real services and {@code HiRestKR/PlugManX/<version>}.
     */
    public static HttpSettings defaults() {
        return new HttpSettings(URI.create("https://api.modrinth.com"), URI.create("https://hangar.papermc.io"), TIMEOUT,
            "HiRestKR/PlugManX/" + PlugManCore.VERSION);
    }

    /**
     * A client that connects with the timeout, speaks HTTP/1.1 and follows no redirect, so a request never ends up
     * at an address nobody configured.
     */
    HttpClient newClient() {
        return HttpClient.newBuilder().connectTimeout(timeout).version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    String modrinthBase() {
        return trim(modrinth);
    }

    String hangarBase() {
        return trim(hangar);
    }

    private static String trim(URI uri) {
        var text = uri.toString();
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }
}
