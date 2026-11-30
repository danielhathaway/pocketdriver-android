package com.example.wifibluetoothrecorder;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Test destination that blocks opening until the activity finishes loading a tab. */
public class BlockingExportProvider extends ContentProvider {
    private static final class Export {
        final File file;
        final CountDownLatch opened = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);

        Export(File file) {
            this.file = file;
        }
    }

    private volatile Export export;

    @Override public boolean onCreate() {
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (method.equals("reset")) {
            export = new Export(new File(Objects.requireNonNull(getContext()).getCacheDir(), "test-recording-export.csv"));
            return Bundle.EMPTY;
        }

        Export current = Objects.requireNonNull(export);
        Bundle result = new Bundle();
        switch (method) {
            case "await_open":
                result.putBoolean("opened", await(current.opened, 15));
                return result;
            case "release":
                current.release.countDown();
                return Bundle.EMPTY;
            case "await_csv":
                if (await(current.closed, 15)) {
                    try {
                        result.putString("csv", new String(Files.readAllBytes(current.file.toPath()), StandardCharsets.UTF_8));
                    } catch (IOException error) {
                        throw new IllegalStateException(error);
                    }
                }
                return result;
            default:
                return super.call(method, arg, extras);
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Export current = Objects.requireNonNull(export);
        current.opened.countDown();
        if (!await(current.release, 60)) throw new FileNotFoundException("Test export was not released");
        try {
            return ParcelFileDescriptor.open(
                current.file,
                ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE,
                new Handler(Looper.getMainLooper()),
                error -> current.closed.countDown()
            );
        } catch (IOException error) {
            FileNotFoundException failure = new FileNotFoundException(error.getMessage());
            failure.initCause(error);
            throw failure;
        }
    }

    private static boolean await(CountDownLatch latch, long seconds) {
        try {
            return latch.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }

    @Override public String getType(Uri uri) {
        return "text/csv";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        throw new UnsupportedOperationException();
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
