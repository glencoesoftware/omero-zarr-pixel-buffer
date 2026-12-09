/*
 * Copyright (C) 2026 Glencoe Software, Inc. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, write to the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 */

package com.glencoesoftware.omero.zarr;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.base.Splitter;
import com.google.common.escape.Escaper;
import com.google.common.net.UrlEscapers;
import dev.zarr.zarrjava.ZarrException;
import dev.zarr.zarrjava.core.Array;
import dev.zarr.zarrjava.core.Attributes;
import dev.zarr.zarrjava.core.Group;
import dev.zarr.zarrjava.store.FilesystemStore;
import dev.zarr.zarrjava.store.HttpStore;
import dev.zarr.zarrjava.store.S3Store;
import dev.zarr.zarrjava.store.Store;
import dev.zarr.zarrjava.store.StoreHandle;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.auth.credentials.InstanceProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.awscore.util.AwsHostNameUtils;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/**
 * Central provider of zarr-java {@link dev.zarr.zarrjava.core.Node} instances
 * for use by the singleton {@link ZarrPixelsService} on behalf of multiple
 * instances of {@link ZarrPixelBuffer}.
 */
public class ZarrNodeProvider {

    private static final org.slf4j.Logger log =
            LoggerFactory.getLogger(ZarrNodeProvider.class);

    /** Group and Array cache size. */
    private final long zarrCacheSize;

    /** Group path vs. Group cache. */
    private final AsyncLoadingCache<URI, Group> zarrGroupCache;

    /** Array path vs. Array cache. */
    private final AsyncLoadingCache<URI, Array> zarrArrayCache;

    /** Stores this provider knows about. */
    private final ConcurrentHashMap<URI, Store> zarrStores =
            new ConcurrentHashMap<URI, Store>();

    /**
     * Default constructor.
     *
     * @param zarrCacheSize The size of each of the {@link Array} and
     *     {@link Group} asynchronous loading cache instances. 
     */
    public ZarrNodeProvider(long zarrCacheSize) {
        this.zarrCacheSize = zarrCacheSize;
        log.debug("Zarr metadata and array cache size: {}", zarrCacheSize);
        zarrGroupCache = Caffeine.newBuilder()
                .maximumSize(this.zarrCacheSize)
                .buildAsync(this::openZarrGroup);
        zarrArrayCache = Caffeine.newBuilder()
                .maximumSize(this.zarrCacheSize)
                .buildAsync(this::openZarrArray);
    }

    /**
     * Resolves a URI against a base URI using {@link URI#resolve(String)}
     * while also preserving the raw URL encoded query and fragment strings.
     *
     * @param base URI to resolve against
     * @param uri The string to be parsed into a URI and resolved against
     *     <code>base</code>; must be URL encoded
     * @return The resulting URI
     */
    public URI resolve(URI base, String uri) {
        StringBuilder builder = new StringBuilder();
        builder.append(uri);
        String query = base.getRawQuery();
        if (query != null) {
            builder.append("?").append(query);
        }
        String fragment = base.getRawFragment();
        if (fragment != null) {
            builder.append("#").append(fragment);
        }
        return base.resolve(builder.toString());
    }

    /**
     * Retrieves the AWS region for a URI.  Defaults to {@link Region.US_EAST_1}
     * if a region cannot be detected.
     *
     * @param uri URI to retrieve a region for; may just be a hostname
     * @return The region
     */
    public Region getRegion(String uri) {
        return AwsHostNameUtils.parseSigningRegion(uri, null)
                .orElse(Region.US_EAST_1);
    }

    /**
     * Throws a {@link RuntimeException} if any of the various AWS SDK
     * environment variables (ex. <code>AWS_ACCESS_KEY_ID</code>) or system
     * properties (ex. <code>aws.accessKeyId</code>) are populated.
     */
    protected void assertNoAwsSystemEnvCredentials() {
        // If AWS Environment or System Properties are set, throw an exception
        // so users will know they are not supported
        if (System.getenv("AWS_ACCESS_KEY_ID") != null
                || System.getenv("AWS_SECRET_ACCESS_KEY") != null
                || System.getenv("AWS_SESSION_TOKEN") != null
                || System.getProperty("aws.accessKeyId") != null
                || System.getProperty("aws.secretAccessKey") != null) {
            throw new RuntimeException(
                    "AWS credentials supplied by environment variables"
                    + " or Java system properties are not supported."
                    + " Please use either named profiles or instance"
                    + " profile credentials.");
        }
    }

    /**
     * Creates an anonymous or profile with instance profile AWS credentials
     * provider based on a set of query parameters.
     *
     * @param params The query parameters map.  If it contains
     *     <code>anonymous</code> an anonymous credentials provider will be
     *     returned.  Otherwise a {@link AwsCredentialsProviderChain} will be
     *     returned with a {@link ProfileCredentialsProvider} using any provided
     *     <code>profile</code> and an
     *     {@link InstanceProfileCredentialsProvider}.
     * @return See above.
     */
    protected AwsCredentialsProvider createAwsCredentialsProvider(
            Map<String, String> params) {
        if (params.containsKey("anonymous")) {
            return AnonymousCredentialsProvider.create();
        } else {
            return AwsCredentialsProviderChain.builder()
                    .addCredentialsProvider(
                            ProfileCredentialsProvider.create(
                                    params.get("profile")))
                    .addCredentialsProvider(
                            InstanceProfileCredentialsProvider.create())
                    .build();
        }
    }

    private Entry<String, String> urlDecodeEntry(Entry<String, String> v) {
        return Map.entry(
                URLDecoder.decode(v.getKey(), StandardCharsets.UTF_8),
                URLDecoder.decode(v.getValue(), StandardCharsets.UTF_8));
    }

    private Map<String, String> parseParams(String query) {
        return Splitter.on('&')
                .trimResults()
                .omitEmptyStrings()
                .withKeyValueSeparator('=')
                .split(Optional.ofNullable(query).orElse(""))
                .entrySet()
                .stream()
                .map(this::urlDecodeEntry)
                .collect(Collectors.toMap(Entry::getKey, Entry::getValue));
    }

    /**
     * Creates an {@link SdkHttpClient} for use when creating an
     * {@link S3Client}.
     *
     * @return See above.
     * @see #createS3Client()
     */
    protected SdkHttpClient createSdkHttpClient() {
        return UrlConnectionHttpClient.builder()
            .socketTimeout(Duration.ofMinutes(5))
            .build();
    }

    /**
     * Creates an {@link S3Client} and checks that no AWS SDK credentials are
     * explicitly set.
     *
     * @param host The endpoint URI or hostname
     * @param query Any URL encoded, stringified query parameters
     * @return See above.
     * @see #createSdkHttpClient()
     */
    protected S3Client createS3Client(String host, String query) {
        URI endpoint;
        try {
            endpoint = new URI("https://" + host); 
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid host: " + host, e);
        }

        assertNoAwsSystemEnvCredentials();

        // Prepare credentials provider
        Region region = getRegion(host);
        Map<String, String> params = parseParams(query);
        log.info("Creating S3Client for host '{}' and query '{}'", host, query);
        return S3Client.builder()
                .httpClient(createSdkHttpClient())
                .endpointOverride(endpoint)
                .region(region)
                .serviceConfiguration(
                        S3Configuration.builder()
                        .pathStyleAccessEnabled(true)
                        .build())
                .credentialsProvider(createAwsCredentialsProvider(params))
                .build();
    }

    /**
     * Creates a {@link FilesystemStore} for a given root path.
     *
     * @param path The root
     * @return See above.
     */
    protected FilesystemStore createFilesystemStore(Path path) {
        // Does Paths.get(...) under the hood
        log.info("Creating FilesystemStore for: {}", path);
        return new FilesystemStore(path);
    }

    /**
     * Creates a {@link HttpStore} for a given root URI.
     *
     * @param uri The root
     * @return See above.
     */
    protected HttpStore createHttpStore(URI uri) {
        // Uses OkHttpClient which handles encoded/non-encoded URLs
        log.info("Creating HttpStore for: {}", uri);
        return new HttpStore(uri.toString());
    }

    /**
     * Creates a {@link S3Store} for a given bucket.
     *
     * @param s3client S3 client that will be associated with the store
     * @param bucketName The bucket name
     * @param prefix The key prefix
     * @return See above.
     */
    protected S3Store createS3Store(
            S3Client s3client, String bucketName, String prefix) {
        log.info("Creating S3Store for bucket '{}' and prefix '{}'",
                bucketName, prefix);
        return new S3Store(s3client, bucketName, prefix);
    }

    /**
     * Creates a Zarr {@link Store} for a given root URI.  Supported URI schemes
     * are:
     * <ul>
     *   <li>file - {@link FilesystemStore}</li>
     *   <li>http(s) - {@link HttpStore}</li>
     *   <li>s3 - {@link S3Store}</li>
     * </ul>
     *
     * @param root The root URI
     * @return See above.
     */
    protected Store createZarrStore(URI root) {
        String scheme = root.getScheme();
        if ("file".equals(scheme)) {
            return createFilesystemStore(Paths.get(root));
        } else if (scheme.startsWith("http")) {
            return createHttpStore(root);
        } else if ("s3".equals(scheme)) {
            S3Client client = createS3Client(
                    root.getHost(), root.getRawQuery());
            // Path starts "/" so the first part is empty, hence index 1
            return createS3Store(client, root.getRawPath().split("/")[1], null);
        }
        return null;
    }

    /**
     * Retrieves a Zarr {@link Store} for a given root URI only computing it if
     * it hasn't been created by this provider already.
     *
     * @param root The root URI
     * @return See above.
     */
    protected Store getZarrStore(URI root) {
        return zarrStores.computeIfAbsent(root, v -> createZarrStore(v));
    }

    /**
     * Gets the Zarr {@link Store} root URI for a given URI.
     *
     * @param uri The root URI
     * @return See above.
     */
    protected URI getRoot(URI uri) {
        String scheme = uri.getScheme();
        if ("file".equals(scheme)) {
            return Paths.get(uri).getRoot().toUri();
        }
        if (scheme.startsWith("http")) {
            return resolve(uri, "/");
        }
        if ("s3".equals(scheme)) {
            String bucket = uri.getRawPath().split("/")[1];
            return resolve(uri, "/" + bucket + "/");
        }
        throw new IllegalArgumentException(
                "Unsupported URI scheme: " + scheme);
    }

    /**
     * Gets a Zarr {@link StoreHandle} for a given URI and {@link Store}..
     *
     * @param store The store the URI is within
     * @param uri The URI to the {@link Node} within the <code>store</code>
     * @return See above.
     */
    protected StoreHandle getStoreHandle(Store store, URI uri) {
        String scheme = uri.getScheme();
        String child;
        if ("file".equals(scheme)) {
            // Relativizing Path against Path as we have no guarantee that when
            // we use URIs that the bases will stay the same.  If a directory
            // is known to exist it is also possible that trailing slashes may
            // be added.
            Path asPath = Paths.get(uri);
            Path root = asPath.getRoot();
            child = root.relativize(asPath).toString();
        } else {  // HTTP or S3
            List<String> parts = new ArrayList<>(
                    Arrays.asList(uri.getRawPath().split("/")));
            // Path starts "/" so the first part is empty
            parts.remove(0);
            if ("s3".equals(scheme)) {
                parts.remove(0);  // Bucket
            }
            child = parts.stream()
                    .map(v -> URLDecoder.decode(v, StandardCharsets.UTF_8))
                    .collect(Collectors.joining("/"));
        }
        return store.resolve(child.replaceAll("/+$", ""));
    }

    /**
     * Gets a Zarr {@link StoreHandle} for a given URI using one of the root
     * stores computed by this class.
     *
     * @param uri The URI to the {@link Node} within the {@link Store}.
     * @return See above.
     */
    protected StoreHandle getStoreHandle(URI uri) {
        return getStoreHandle(getZarrStore(getRoot(uri)), uri);
    }

    /**
     * Opens a Zarr group at a given path URI.  To minimize the number of calls
     * especially for Zarr groups stored remotely, this first tries to open a
     * group compliant with version 3 of the Zarr specification and falls back
     * to version 2 of the Zarr specification.
     *
     * @param uri Location of a Zarr group
     * @return Group including its metadata
     */
    protected Group openZarrGroup(URI uri)
        throws IOException, IllegalArgumentException, URISyntaxException {
        StoreHandle handle = getStoreHandle(uri);
        try {
            return dev.zarr.zarrjava.v3.Group.open(handle);
        } catch (IOException e) {
            return dev.zarr.zarrjava.v2.Group.open(handle);
        }
    }

    /**
     * Gets a Zarr group at a given path URI from in memory cache if available
     * or loads it from the appropriate Zarr store.
     *
     * @param uri Location of a Zarr group
     * @return Group including its metadata
     */
    public Group getZarrGroup(URI uri) 
            throws InterruptedException, ExecutionException {
        return zarrGroupCache.get(uri).get();
    }

    /**
     * Opens a Zarr aray at a given URI. To minimize the number of calls
     * especially for Zarr arrays stored remotely, this first tries to open an
     * array compliant with version 3 of the Zarr specification and falls back
     * to version 2 of the Zarr specification.
     *
     * @param uri Location of a Zarr array
     * @return Array including metadata
     */
    protected Array openZarrArray(URI uri)
        throws IOException, IllegalArgumentException, URISyntaxException,
            ZarrException {
        StoreHandle handle = getStoreHandle(uri);
        try {
            return dev.zarr.zarrjava.v3.Array.open(handle);
        } catch (IOException e) {
            return dev.zarr.zarrjava.v2.Array.open(handle);
        }
    }

    /**
     * Gets a Zarr array at a given path URI from in memory cache if available
     * or loads it from the appropriate Zarr store.
     *
     * @param uri Location of a Zarr array
     * @return Array including its metadata
     */
    public Array getZarrArray(URI uri)
            throws InterruptedException, ExecutionException {
        return zarrArrayCache.get(uri).get();
    }

    /**
     * Resolves an OME-Zarr multiscales dataset against a root URI.
     *
     * @param root The root URI
     * @param dataset The dataset attributes
     * @return See above.
     */
    protected URI resolveDatasetUri(URI root, Attributes dataset) {
        Escaper escaper = UrlEscapers.urlPathSegmentEscaper();
        StringBuilder builder = new StringBuilder();
        String basePath = root.getRawPath();
        builder.append(basePath);
        if (!basePath.endsWith("/")) {
            builder.append("/");
        }
        builder.append(
            Stream.of(dataset.getString("path").split("/"))
                .map(v -> escaper.escape(v))
                .collect(Collectors.joining("/"))
        );
        return resolve(root, builder.toString());
    }

}
