package eu.faircode.email;

/*
    This file is part of FairEmail.

    FairEmail is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    FairEmail is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with FairEmail.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2018-2026 by Marcel Bokhorst (M66B)
*/

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.preference.PreferenceManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import javax.net.ssl.HttpsURLConnection;

final class EasyPrivacy {
    static final String BASE_URI = "https://easylist.to/";
    static final String LIST_URI = BASE_URI + "easylist/easyprivacy.txt";
    private static final int FETCH_TIMEOUT = 20 * 1000;
    private static final int MAX_SIZE = 5 * 1024 * 1024;
    private static final Object FILTER_LOCK = new Object();
    private static volatile EasyPrivacyFilter filter;

    static void init(Context context) {
        File file = getFile(context);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (file.exists() && isEnabled(prefs) && filter == null)
            Helper.getSerialExecutor().submit(() -> {
                synchronized (EasyPrivacy.class) {
                    try {
                        if (filter == null && isEnabled(prefs)) {
                            EasyPrivacyFilter loaded = read(file);
                            synchronized (FILTER_LOCK) {
                                if (isEnabled(prefs) && filter == null)
                                    filter = loaded;
                            }
                        }
                    } catch (Throwable ex) {
                        Log.e(ex);
                    }
                }
            });
    }

    static boolean hasList(Context context) {
        return getFile(context).length() > 0;
    }

    static void clearIfDisabled(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        synchronized (FILTER_LOCK) {
            if (!isEnabled(prefs))
                filter = null;
        }
    }

    static boolean blocks(Uri uri) {
        long start = new Date().getTime();
        EasyPrivacyFilter current = filter;
        boolean blocked = (current != null && current.blocks(uri.toString(), uri.getHost()));
        long end = new Date().getTime();
        Log.i("EasyPrivacy elapsed=" + (end - start) + " blocks=" + blocked + " uri=" + uri);
        return blocked;
    }

    static boolean blocksLink(Uri uri) {
        long start = new Date().getTime();
        EasyPrivacyFilter current = filter;
        boolean blocked = (current != null && current.blocksLink(uri.toString(), uri.getHost()));
        long end = new Date().getTime();
        Log.i("EasyPrivacy elapsed=" + (end - start) + " blocksLink=" + blocked + " uri=" + uri);
        return blocked;
    }

    static synchronized void download(Context context) throws IOException {
        File file = getFile(context);
        File temporary = new File(context.getFilesDir(), "easyprivacy.tmp");
        HttpsURLConnection connection = (HttpsURLConnection) new URL(LIST_URI).openConnection();
        connection.setRequestMethod("GET");
        connection.setReadTimeout(FETCH_TIMEOUT);
        connection.setConnectTimeout(FETCH_TIMEOUT);
        ConnectionHelper.setUserAgent(context, connection);
        Log.i("GET " + LIST_URI);

        try {
            int status = connection.getResponseCode();
            if (status != HttpsURLConnection.HTTP_OK)
                throw new FileNotFoundException("Error " + status + ": " + connection.getResponseMessage());
            int expected = connection.getContentLength();
            if (expected > MAX_SIZE)
                throw new IOException("EasyPrivacy list is too large");

            int size = 0;
            try (InputStream is = new BufferedInputStream(connection.getInputStream());
                 OutputStream os = new BufferedOutputStream(new FileOutputStream(temporary))) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    size += read;
                    if (size > MAX_SIZE)
                        throw new IOException("EasyPrivacy list is too large");
                    os.write(buffer, 0, read);
                }
            }
            if (expected >= 0 && size != expected)
                throw new IOException("Incomplete EasyPrivacy download");

            EasyPrivacyFilter updated = read(temporary);
            if (!temporary.renameTo(file))
                throw new IOException("Could not save EasyPrivacy list");

            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            synchronized (FILTER_LOCK) {
                filter = isEnabled(prefs) ? updated : null;
            }
            prefs.edit().putLong("easyprivacy_last", new Date().getTime()).apply();
        } finally {
            connection.disconnect();
            if (temporary.exists() && !temporary.delete())
                Log.w("Could not delete " + temporary);
        }
    }

    private static EasyPrivacyFilter read(File file) throws IOException {
        if (file.length() > MAX_SIZE)
            throw new IOException("EasyPrivacy list is too large");
        try (InputStreamReader reader = new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8)) {
            return EasyPrivacyFilter.parse(reader);
        }
    }

    private static boolean isEnabled(SharedPreferences prefs) {
        return (prefs.getBoolean("easyprivacy_images", false) ||
                prefs.getBoolean("easyprivacy_links", false));
    }

    private static File getFile(Context context) {
        return new File(context.getFilesDir(), "easyprivacy.txt");
    }
}
