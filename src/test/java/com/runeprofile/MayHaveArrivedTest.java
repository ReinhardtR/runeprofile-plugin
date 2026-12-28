package com.runeprofile;

import com.google.gson.JsonSyntaxException;
import com.runeprofile.utils.RuneProfileApiException;
import org.junit.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CompletionException;

import static org.junit.Assert.assertEquals;

public class MayHaveArrivedTest {
    @Test
    public void noAnswerMayHaveArrived() {
        check(true, new SocketTimeoutException("timeout"));
        check(true, new SocketTimeoutException("Read timed out"));
        check(true, new IOException("unexpected end of stream"));
        check(true, new RuneProfileApiException("Error reading response body"));
        check(true, new JsonSyntaxException("not json"));
        check(true, new RuneProfileApiException("Request failed (524)", null, 524));
    }

    @Test
    public void refusedOrNeverSentDidNot() {
        check(false, new RuneProfileApiException("Something unexpected went wrong.", "UnexpectedError", 500));
        check(false, new RuneProfileApiException("Request failed (403)", null, 403));
        check(false, new ConnectException("Failed to connect"));
        check(false, new SocketTimeoutException("failed to connect to host after 10000ms"));
        check(false, new SocketTimeoutException("connect timed out"));
        check(false, new UnknownHostException("api.runeprofile.com"));
        check(false, new IllegalStateException("Invalid player state after fetching player data"));
    }

    private static void check(boolean expected, Throwable failure) {
        assertEquals(failure.toString(), expected, RuneProfileApiClient.mayHaveArrived(failure));
        assertEquals(failure.toString(), expected, RuneProfileApiClient.mayHaveArrived(new CompletionException(failure)));
    }
}
