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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.zarr.zarrjava.ZarrException;
import dev.zarr.zarrjava.core.Attributes;
import dev.zarr.zarrjava.store.FilesystemStore;
import dev.zarr.zarrjava.store.HttpStore;
import dev.zarr.zarrjava.store.S3Store;
import dev.zarr.zarrjava.store.StoreHandle;
import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/** Unit test for ZarrNodeProvider. */
public class ZarrNodeProviderTest {

    final ZarrNodeProvider provider;

    /** Test constructor. */
    public ZarrNodeProviderTest() {
        provider = spy(new ZarrNodeProvider(0));
    }

    private void assertUsEast1BuckMyTestPathNoQuery(StoreHandle v) {
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] { "my/test/path" }, v.keys);
        verify(provider)
            .createS3Client(eq("s3.us-east-1.amazonaws.com"), isNull());
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(new HashMap<String, String>()));
    }

    @Test
    public void testS3Path() throws URISyntaxException {
        URI v = new URI("s3://s3.us-east-1.amazonaws.com/buck/my/test/path");
        assertEquals(
                new URI("s3://s3.us-east-1.amazonaws.com/buck/"),
                provider.getRoot(v));
        assertUsEast1BuckMyTestPathNoQuery(provider.getStoreHandle(v));
        verify(provider)
            .createAwsCredentialsProvider(eq(new HashMap<String, String>()));
    }

    @Test
    public void testS3SameRootOnlyOneStore() throws URISyntaxException {
        URI a = new URI("s3://s3.us-east-1.amazonaws.com/buck/my/test/path");
        URI b = new URI("s3://s3.us-east-1.amazonaws.com/buck/my/test/path2");
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createS3Store(any(), any(), any());
    }

    @Test
    public void testS3PathTrailingSlash() throws URISyntaxException {
        assertUsEast1BuckMyTestPathNoQuery(provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/")));
    }

    @Test
    public void testS3PathTrailingSlashes() throws URISyntaxException {
        assertUsEast1BuckMyTestPathNoQuery(provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path////")));
        verify(provider)
            .createAwsCredentialsProvider(eq(new HashMap<String, String>()));
    }

    private void assertUsEast1BuckMyTestPathQuery(StoreHandle v) {
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] { "my/test/path" }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("test=zarr.zarr"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("test", "zarr.zarr")));
    }

    @Test
    public void testS3PathWithQuery() throws URISyntaxException {
        URI v = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path?test=zarr.zarr");
        assertEquals(
                new URI("s3://s3.us-east-1.amazonaws.com/buck/?test=zarr.zarr"),
                provider.getRoot(v));
        assertUsEast1BuckMyTestPathQuery(provider.getStoreHandle(v));
    }

    @Test
    public void testS3PathWithQuerySameRootOnlyOneStore()
            throws URISyntaxException {
        URI a = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path?test=zarr.zarr");
        URI b = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path2?test=zarr.zarr");
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createS3Store(any(), any(), any());
    }

    @Test
    public void testS3PathWithQueryTrailingSlash() throws URISyntaxException {
        assertUsEast1BuckMyTestPathQuery(provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/?test=zarr.zarr")));
    }

    @Test
    public void testS3PathWithQueryTrailingSlashes() throws URISyntaxException {
        URI v = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path////?test=zarr.zarr");
        assertUsEast1BuckMyTestPathQuery(provider.getStoreHandle(v));
    }

    @Test
    public void testS3PathWithQuestionMarkAndWithQuery()
            throws URISyntaxException {
        StoreHandle v = provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path%3Fquery=test1?query=test2"));
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] { "my/test/path?query=test1" }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("query=test2"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("query", "test2")));
    }

    @Test
    public void testS3PathWithQueryWithForwardSlashes()
            throws URISyntaxException {
        StoreHandle v = provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path?/more/query=test1"));
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] { "my/test/path" }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("/more/query=test1"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("/more/query", "test1")));
    }

    @Test
    public void testS3PathAnonymous() throws URISyntaxException {
        URI uri = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/myfile.zarr?anonymous=true");
        StoreHandle v = provider.getStoreHandle(uri);
        assertEquals(
                new URI("s3://s3.us-east-1.amazonaws.com/buck/?anonymous=true"),
                provider.getRoot(uri));
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] { "my/test/path/myfile.zarr" }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("anonymous=true"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("anonymous", "true")));
    }

    @Test
    public void testS3PathAnonymousSameRootOnlyOneStore()
            throws URISyntaxException {
        URI a = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/myfile.zarr?anonymous=true");
        URI b = new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/myfile2.zarr?anonymous=true");
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createS3Store(any(), any(), any());
    }

    @Test
    public void testS3PathWithQuestionMarkAnonymous()
            throws URISyntaxException {
        StoreHandle v = provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/"
                + "myfile=%3Fwithquestionmark.zarr?anonymous=true"));
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] {
            "my/test/path/myfile=?withquestionmark.zarr"
        }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("anonymous=true"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("anonymous", "true")));
    }

    @Test
    public void testS3PathWithProfileWithEqualsAndSpaces()
            throws URISyntaxException {
        StoreHandle v = provider.getStoreHandle(new URI(
                "s3://s3.us-east-1.amazonaws.com/buck/my/test/path/"
                + "myfile=%3Fwithquestionmark.zarr?profile=test%3D%20name"));
        assertTrue(v.store instanceof S3Store);
        assertArrayEquals(new String[] {
            "my/test/path/myfile=?withquestionmark.zarr"
        }, v.keys);
        verify(provider)
            .createS3Client(
                    eq("s3.us-east-1.amazonaws.com"), eq("profile=test%3D%20name"));
        verify(provider)
            .createS3Store(isNotNull(), eq("buck"), isNull());
        verify(provider)
            .createAwsCredentialsProvider(eq(Map.of("profile", "test= name")));
    }

    @Test
    public void testS3GetStoreHandle() throws URISyntaxException {
        S3Client s3client = provider.createS3Client("host", null);
        S3Store store = provider.createS3Store(s3client, "buck", null);
        StoreHandle v = provider.getStoreHandle(
                store, new URI("s3://host/buck/a/0"));
        assertArrayEquals(new String[] { "a/0" }, v.keys);
    }

    @Test
    public void testRegionFromUriUsEast1() throws URISyntaxException {
        when(provider.getRegion("s3.us-east-1.amazonaws.com"))
            .thenReturn(Region.US_EAST_1);
    }

    @Test
    public void testRegionFromUriUsWest2() throws URISyntaxException {
        when(provider.getRegion("s3.us-west-2.amazonaws.com/buck/path"))
            .thenReturn(Region.US_WEST_2);
    }

    @Test
    public void testRegionFromUriGCS() throws URISyntaxException {
        when(provider.getRegion("storage.googleapis.com"))
            .thenReturn(Region.US_EAST_1);
    }

    @Test
    public void testRegionFromUriLivingObjects() throws URISyntaxException {
        when(provider.getRegion("livingobjects.ebi.ac.uk"))
            .thenReturn(Region.US_EAST_1);
    }

    @Test
    public void testFilesystemStore() throws URISyntaxException {
        // We don't support Windows paths in the server but to make sure these
        // test cases can run on Windows we need the absolute path.  On Windows
        // a root anchored UNIX style path is actually a relative one against
        // the current drive letter.
        Path path = Paths.get("/foo/bar.zarr/0").toAbsolutePath();
        URI uri = path.toUri();
        StoreHandle v = provider.getStoreHandle(uri);
        assertEquals(path.getRoot().toUri(), provider.getRoot(uri));
        assertTrue(v.store instanceof FilesystemStore);
        // File system store uses Path internally so keys will be resolved
        // internally to the node provider using the platform native path
        // separator.
        assertArrayEquals(new String[] {
            String.join(File.separator, new String[] { "foo", "bar.zarr", "0" })
        }, v.keys);
        verify(provider).createFilesystemStore(eq(path.getRoot()));
    }

    @Test
    public void testFilesystemStoreSameRootOnlyOneStore()
            throws URISyntaxException {
        URI a = Paths.get("/foo/bar.zarr/0").toAbsolutePath().toUri();
        URI b = Paths.get("/foo/bar.zarr/1").toAbsolutePath().toUri();;
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createFilesystemStore(any());
    }

    @Test
    public void testHttpStore() throws URISyntaxException {
        URI uri = new URI("https://foo.com/foo/bar.zarr/0");
        StoreHandle v = provider.getStoreHandle(uri);
        assertEquals(new URI("https://foo.com/"), provider.getRoot(uri));
        assertTrue(v.store instanceof HttpStore);
        assertArrayEquals(new String[] { "foo/bar.zarr/0" }, v.keys);
        verify(provider).createHttpStore(new URI("https://foo.com/"));
    }

    @Test
    public void testHttpStoreSameRootOnlyOneStore()
            throws URISyntaxException {
        URI a = new URI("https://foo.com/foo/bar.zarr/0");
        URI b = new URI("https://foo.com/foo/bar.zarr/1");
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createHttpStore(any());
    }

    @Test
    public void testHttpStoreQueryStringAndFragment()
            throws URISyntaxException, ZarrException {
        URI uri = new URI("https://foo.com/foo/bar.zarr/0?abc=def#something");
        StoreHandle v = provider.getStoreHandle(uri);
        assertEquals(
                new URI("https://foo.com/?abc=def#something"),
                provider.getRoot(uri));
        assertTrue(v.store instanceof HttpStore);
        assertArrayEquals(new String[] { "foo/bar.zarr/0" }, v.keys);
        verify(provider).createHttpStore(
                new URI("https://foo.com/?abc=def#something"));
    }

    @Test
    public void testHttpStoreQueryStringAndFragementSameRootOnlyOneStore()
            throws URISyntaxException {
        URI a = new URI("https://foo.com/foo/bar.zarr/0?abc=def#something");
        URI b = new URI("https://foo.com/foo/bar.zarr/1?abc=def#something");
        provider.getStoreHandle(a);
        provider.getStoreHandle(b);
        verify(provider, times(1)).createHttpStore(any());
    }

    @Test
    public void testIllegalScheme() {
        assertThrows(IllegalArgumentException.class, () -> {
            provider.getRoot(new URI("invalid://a/b"));
        });
    }

    @Test
    public void testResolveDatasetUri() throws URISyntaxException {
        Attributes attributes = new Attributes();
        attributes.put("path", "0");
        assertEquals(
                new URI("s3://host/buck/a/b/0"),
                provider.resolveDatasetUri(
                        new URI("s3://host/buck/a/b"), attributes));
    }

    @Test
    public void testResolveDatasetUriSpecialCharacters()
            throws URISyntaxException {
        Attributes attributes = new Attributes();
        attributes.put("path", "0?#");
        assertEquals(
                new URI("s3://host/buck/a/b/0%3F%23"),
                provider.resolveDatasetUri(
                        new URI("s3://host/buck/a/b"), attributes));
    }

    @Test
    public void testResolveDatasetUriWithSlashes()
            throws URISyntaxException {
        Attributes attributes = new Attributes();
        attributes.put("path", "0/0");
        assertEquals(
                new URI("s3://host/buck/a/b/0/0"),
                provider.resolveDatasetUri(
                        new URI("s3://host/buck/a/b"), attributes));
    }

    @Test
    public void testResolveDatasetUriWithSlashesAndSpecialCharacters()
            throws URISyntaxException {
        Attributes attributes = new Attributes();
        attributes.put("path", "0#/0?");
        assertEquals(
                new URI("s3://host/buck/a/b/0%23/0%3F"),
                provider.resolveDatasetUri(
                        new URI("s3://host/buck/a/b"), attributes));
    }

}
