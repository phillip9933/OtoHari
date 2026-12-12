package app.droppedneedle.mobile;

import static org.junit.Assert.assertEquals;

import android.content.ServiceConnection;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class PlaybackBindingTest {
    private final ArrayList<ServiceConnection> attempts = new ArrayList<>();
    private final ArrayList<Boolean> answers = new ArrayList<>();
    private int releases;
    private final PlaybackBinding binding = new PlaybackBinding(connection -> {
        attempts.add(connection);
        return true;
    }, connection -> releases++);

    @Test public void destructionRejectsWaitingAndPostedCommandsWithoutRebinding() {
        binding.whenReady(answers::add);
        binding.whenReady(answers::add);
        binding.close();
        attempts.get(0).onServiceConnected(null, null);
        binding.whenReady(answers::add);
        binding.close();
        assertEquals(List.of(false, false, false), answers);
        assertEquals(1, attempts.size());
        assertEquals(1, releases);
    }

    @Test public void lateCallbacksDoNotStealPendingCommandsFromRetry() {
        binding.whenReady(answers::add);
        ServiceConnection first = attempts.get(0);
        first.onBindingDied(null);
        binding.whenReady(answers::add);
        first.onServiceConnected(null, null);
        first.onNullBinding(null);
        assertEquals(List.of(false), answers);
        ServiceConnection second = attempts.get(1);
        second.onServiceConnected(null, null);
        binding.whenReady(answers::add);
        second.onServiceDisconnected(null);
        binding.whenReady(answers::add);
        assertEquals(List.of(false, true, true), answers);
        second.onServiceConnected(null, null);
        binding.close();
        assertEquals(List.of(false, true, true, true), answers);
        assertEquals(2, releases);
    }

    @Test public void failedBindCanRetryAndNullBindingReleasesItsConnection() {
        PlaybackBinding retry = new PlaybackBinding(connection -> {
            attempts.add(connection);
            if (attempts.size() == 1) throw new SecurityException();
            return attempts.size() == 3;
        }, connection -> {
            releases++;
            if (attempts.size() == 1) throw new IllegalArgumentException("Not registered");
        });
        for (int i = 0; i < 3; i++) retry.whenReady(answers::add);
        attempts.get(2).onNullBinding(null);
        retry.close();
        assertEquals(List.of(false, false, false), answers);
        assertEquals(3, releases);
    }
}
