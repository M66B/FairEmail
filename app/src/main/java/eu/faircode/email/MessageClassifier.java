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
import android.database.Cursor;
import android.os.Build;
import android.text.TextUtils;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;

import androidx.annotation.NonNull;
import androidx.core.util.AtomicFile;
import androidx.preference.PreferenceManager;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import javax.mail.Address;
import javax.mail.internet.InternetAddress;

public class MessageClassifier {
    private static final int VERSION = 5;
    private static final int MAX_WORDS = 1000;
    private static final int MAX_EXAMPLES_PER_FOLDER = 256;
    private static final int MIN_EXAMPLES = 3;
    private static final int MAX_LEGACY_WEIGHT = 32;
    private static final int RECOVERY_EXAMPLES = 32;
    private static final int RECOVERY_SCAN_LIMIT = 128;

    private static Model model = new Model();
    private static boolean loaded;
    private static boolean dirty;
    private static boolean newerVersion;

    static void classify(EntityMessage message, EntityFolder folder, boolean added, Context context) {
        try {
            EntityFolder target = updateModel(message, folder, added, context);
            if (target != null && queueMove(DB.getInstance(context), context, message, folder, target))
                message.ui_hide = true;
        } catch (Throwable ex) {
            Log.e(ex);
        }
    }

    private static synchronized EntityFolder updateModel(
            EntityMessage message, EntityFolder folder, boolean added, Context context) throws IOException {
        Long account = folder.account;
        Long folderId = folder.id;
        Long messageId = message.id;
        if (account == null || folderId == null || messageId == null || !Objects.equals(message.account, account))
            return null;

        if (!added) {
            if (loaded || hasSnapshot(context)) {
                load(context);
                FolderStats stats = model.folders.get(folderId);
                if (stats != null && stats.account == account && stats.remove(messageId))
                    dirty = true;
            }
            return null;
        }

        if (!isEnabled(context) || !folder.auto_classify_source || message.ui_hide)
            return null;

        load(context);
        if (newerVersion)
            return null;

        DB db = DB.getInstance(context);
        recoverNextFolder(db, context, account, messageId);

        String identity = serverIdentity(message);
        FolderStats current = model.folders.get(folderId);
        if (current != null && current.account == account && current.contains(messageId, identity)) {
            if (current.link(messageId, identity))
                dirty = true;
            return null;
        }

        Set<String> words = getWords(message, context);
        if (words.isEmpty())
            return null;

        EntityFolder target = null;
        Set<String> classified = model.classified.get(account);
        if (!model.recovery.containsValue(account) && canMove(message, folder) &&
                (classified == null || !classified.contains(message.msgid)))
            target = selectTarget(db, context, message, folder, words);

        // The score uses the model before this message becomes a training example.
        if (learn(model, account, folderId, messageId, identity, words))
            dirty = true;

        return target;
    }

    private static boolean canMove(EntityMessage message, EntityFolder folder) {
        return !EntityFolder.JUNK.equals(folder.type) &&
                !TextUtils.isEmpty(message.msgid) &&
                !message.hasKeyword(MessageHelper.FLAG_CLASSIFIED) &&
                (!message.hasKeyword(MessageHelper.FLAG_FILTERED) || BuildConfig.DEBUG);
    }

    private static String serverIdentity(EntityMessage message) {
        Long uid = message.uid;
        if (uid == null || uid <= 0 || TextUtils.isEmpty(message.msgid))
            return null;
        return uid + ":" + message.msgid;
    }

    private static EntityFolder selectTarget(
            DB db, Context context, EntityMessage message, EntityFolder source, Set<String> words) {
        EntityFolder bestFolder = null;
        int bestExamples = 0;
        double best = -1;
        double second = -1;
        Iterator<Map.Entry<Long, FolderStats>> iterator = model.folders.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, FolderStats> entry = iterator.next();
            FolderStats stats = entry.getValue();
            if (!Objects.equals(stats.account, source.account))
                continue;

            EntityFolder folder = db.folder().getFolder(entry.getKey());
            if (!isTrainingFolder(folder, stats.account)) {
                iterator.remove();
                dirty = true;
                continue;
            }
            int examples = stats.size();
            if (examples == 0)
                continue;

            double score = stats.score(words);
            EntityLog.log(context, EntityLog.Type.Classification, message,
                    "Classifier " + folder.name + " score=" + score + " examples=" + examples);
            if (score > best) {
                second = best;
                best = score;
                bestExamples = examples;
                bestFolder = folder;
            } else if (score > second) {
                second = score;
            }
        }

        if (bestFolder == null || second < 0 || bestExamples < MIN_EXAMPLES)
            return null;

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        double minimum = Math.max(0, Math.min(100, prefs.getInt("class_min_probability", 15))) / 100.0;
        double difference = Math.max(0, Math.min(100, prefs.getInt("class_min_difference", 50))) / 100.0;
        if (best <= minimum || best - second <= best * difference ||
                Objects.equals(bestFolder.id, source.id) || !bestFolder.auto_classify_target)
            return null;

        return bestFolder;
    }

    private static boolean queueMove(
            DB db, Context context, EntityMessage message, EntityFolder source, EntityFolder target) {
        if (!isEnabled(context))
            return false;

        boolean pro = ActivityBilling.isPro(context);
        db.beginTransaction();
        try {
            EntityFolder currentSource = db.folder().getFolder(source.id);
            if (!isTrainingFolder(currentSource, source.account))
                return false;

            EntityMessage currentMessage = db.message().getMessage(message.id);
            if (currentMessage == null || currentMessage.ui_hide ||
                    !Objects.equals(currentMessage.account, source.account) ||
                    !Objects.equals(currentMessage.folder, source.id) ||
                    !Objects.equals(currentMessage.msgid, message.msgid) ||
                    !canMove(currentMessage, currentSource))
                return false;

            EntityFolder currentTarget = db.folder().getFolder(target.id);
            if (currentTarget == null || !Objects.equals(currentTarget.account, source.account) ||
                    !currentTarget.auto_classify_source || !currentTarget.auto_classify_target)
                return false;

            boolean junk = EntityFolder.JUNK.equals(currentTarget.type);
            if ((!junk && !pro) || (junk && currentMessage.isNotJunk(context)))
                return false;

            EntityOperation.queue(context, currentMessage, EntityOperation.KEYWORD, MessageHelper.FLAG_CLASSIFIED, true);
            EntityOperation.queue(context, currentMessage, EntityOperation.MOVE, currentTarget.id, false, true);
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    private static boolean isTrainingFolder(EntityFolder folder, long account) {
        return folder != null && folder.auto_classify_source && Objects.equals(folder.account, account);
    }

    private static Set<String> getWords(EntityMessage message, Context context) throws IOException {
        Set<String> words = new LinkedHashSet<>();
        File file = message.getFile(context);
        if (!file.isFile())
            return words;

        List<String> texts = new ArrayList<>();
        for (Address[] addresses : Arrays.asList(message.from, message.to, message.cc,
                message.bcc, message.reply, message.return_path))
            if (addresses != null)
                for (Address address : addresses)
                    if (address instanceof InternetAddress) {
                        InternetAddress internet = (InternetAddress) address;
                        texts.add(internet.getAddress());
                        texts.add(internet.getPersonal());
                    }
        texts.add(message.subject);

        int remaining = MAX_WORDS;
        for (String text : texts) {
            remaining = tokenize(text, remaining, words);
            if (remaining == 0)
                return words;
        }

        tokenize(HtmlHelper.getFullText(context, file), remaining, words);
        return words;
    }

    private static int tokenize(String text, int remaining, Set<String> words) {
        if (TextUtils.isEmpty(text))
            return remaining;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            java.text.BreakIterator boundary = java.text.BreakIterator.getWordInstance();
            boundary.setText(text);
            int start = boundary.first();
            for (int end = boundary.next(); end != java.text.BreakIterator.DONE && remaining > 0; end = boundary.next()) {
                String word = normalizeWord(text.substring(start, end));
                if (word != null) {
                    words.add(word);
                    remaining--;
                }
                start = end;
            }
        } else {
            android.icu.text.BreakIterator boundary = android.icu.text.BreakIterator.getWordInstance();
            boundary.setText(text);
            int start = boundary.first();
            for (int end = boundary.next(); end != android.icu.text.BreakIterator.DONE && remaining > 0; end = boundary.next()) {
                String word = normalizeWord(text.substring(start, end));
                if (word != null) {
                    words.add(word);
                    remaining--;
                }
                start = end;
            }
        }

        return remaining;
    }

    private static String normalizeWord(String text) {
        String word = text.trim().toLowerCase(Locale.ROOT);
        if (word.length() < 2)
            return null;

        boolean letter = false;
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            if (Character.isDigit(cp))
                return null;
            letter |= Character.isLetter(cp);
            i += Character.charCount(cp);
        }

        return letter ? word : null;
    }

    private static boolean learn(
            Model destination, long account, long folder, long message, String identity, Set<String> words) {
        if (words.isEmpty())
            return false;

        FolderStats stats = destination.folders.get(folder);
        if (stats == null || stats.account != account) {
            stats = new FolderStats(account);
            destination.folders.put(folder, stats);
        }

        return stats.add(message, identity, words);
    }

    // Take one folder off the queue before attempting recovery.
    private static void recoverNextFolder(DB db, Context context, Long account, long currentMessage) {
        Iterator<Map.Entry<Long, Long>> iterator = model.recovery.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Long> entry = iterator.next();
            long folderId = entry.getKey();
            long owner = entry.getValue();
            if (account != null && account != owner)
                continue;

            iterator.remove();
            dirty = true;

            try {
                EntityFolder folder = db.folder().getFolder(folderId);
                if (isTrainingFolder(folder, owner))
                    recoverFolder(db, context, owner, folderId, currentMessage);
            } catch (RuntimeException ex) {
                // Cache recovery is best effort. Live training can continue if it is unavailable.
                Log.e(ex);
            }

            return;
        }
    }

    private static void recoverFolder(DB db, Context context, long account, long folder, long currentMessage) {
        FolderStats existing = model.folders.get(folder);
        int remaining = RECOVERY_EXAMPLES;
        if (existing != null && existing.account == account)
            remaining -= existing.examples.size();
        if (remaining <= 0)
            return;

        // Scan a single batch of downloaded messages, excluding the message being classified.
        List<Long> messages = new ArrayList<>();
        try (Cursor cursor = db.message().getMessagesByFolder(account, folder, currentMessage, RECOVERY_SCAN_LIMIT)) {
            while (cursor.moveToNext())
                messages.add(cursor.getLong(0));
        }

        int recovered = 0;
        for (long id : messages) {
            if (remaining <= 0)
                break;

            EntityMessage message = db.message().getMessage(id);
            if (message == null || message.ui_hide || !Objects.equals(message.folder, folder) ||
                    !Objects.equals(message.account, account) || message.hasKeyword(MessageHelper.FLAG_CLASSIFIED))
                continue;
            String identity = serverIdentity(message);
            FolderStats current = model.folders.get(folder);
            if (current != null && current.account == account && current.contains(id, identity)) {
                if (current.link(id, identity))
                    dirty = true;
                continue;
            }

            Set<String> words;
            try {
                words = getWords(message, context);
            } catch (IOException | RuntimeException ex) {
                Log.e(ex);
                continue;
            }
            if (learn(model, account, folder, id, identity, words)) {
                dirty = true;
                recovered++;
                remaining--;
            }
        }
        Log.i("Classifier recovered account=" + account + " folder=" + folder + " examples=" + recovered);
    }

    private static void scheduleRecovery(DB db, Model destination, Set<Long> accounts) {
        try {
            List<Long> ids = new ArrayList<>();
            try (Cursor cursor = db.folder().getFolderIds()) {
                while (cursor.moveToNext())
                    ids.add(cursor.getLong(0));
            }
            for (long id : ids) {
                if (destination.folders.containsKey(id))
                    continue;

                EntityFolder folder = db.folder().getFolder(id);
                Long account = (folder == null ? null : folder.account);
                if (account != null && folder.auto_classify_source && (accounts == null || accounts.contains(account)))
                    destination.recovery.put(id, account);
            }
        } catch (RuntimeException ex) {
            Log.e(ex);
        }
    }

    static synchronized void cleanup(@NonNull Context context) {
        try {
            load(context);
            if (newerVersion)
                return;

            DB db = DB.getInstance(context);
            Iterator<Map.Entry<Long, FolderStats>> folders = model.folders.entrySet().iterator();
            while (folders.hasNext()) {
                Map.Entry<Long, FolderStats> entry = folders.next();
                if (entry.getValue().size() == 0 ||
                        !isTrainingFolder(db.folder().getFolder(entry.getKey()), entry.getValue().account)) {
                    folders.remove();
                    dirty = true;
                }
            }

            Iterator<Map.Entry<Long, Set<String>>> accounts = model.classified.entrySet().iterator();
            while (accounts.hasNext()) {
                Map.Entry<Long, Set<String>> entry = accounts.next();
                Iterator<String> msgids = entry.getValue().iterator();
                while (msgids.hasNext()) {
                    List<EntityMessage> messages = db.message().getMessagesByMsgId(entry.getKey(), msgids.next());
                    if (messages != null && messages.isEmpty()) {
                        msgids.remove();
                        dirty = true;
                    }
                }
                if (entry.getValue().isEmpty())
                    accounts.remove();
            }

            if (isEnabled(context))
                recoverNextFolder(db, context, null, -1);

            save(context);
        } catch (Throwable ex) {
            Log.e(ex);
        }
    }

    static synchronized void clear(@NonNull Context context) {
        model = new Model();
        loaded = true;
        dirty = true;
        newerVersion = false;
        Log.i("Classifier data cleared");
    }

    static boolean isEnabled(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean("classification", false);
    }

    static File getFile(@NonNull Context context, boolean backup) {
        return new File(context.getFilesDir(), backup ? "classifier.backup" : "classifier.json");
    }

    private static boolean hasSnapshot(Context context) {
        File base = getFile(context, false);
        return base.exists() || getFile(context, true).exists() || new File(base.getPath() + ".bak").exists();
    }

    static long getSize(Context context) {
        try {
            return getFile(context, false).length();
        } catch (Throwable ex) {
            return -1L;
        }
    }

    static synchronized void save(@NonNull Context context) throws IOException {
        if (!dirty || newerVersion)
            return;

        File base = getFile(context, false);
        AtomicFile atomic = new AtomicFile(base);
        FileOutputStream stream = atomic.startWrite();
        boolean finished = false;
        try {
            // AtomicFile owns the stream and closes it in finishWrite or failWrite.
            JsonWriter writer = new JsonWriter(new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8)));
            writeModel(writer);
            writer.flush();
            stream.getFD().sync();
            atomic.finishWrite(stream);
            finished = true;

            if (!base.isFile() || new File(base.getPath() + ".new").exists() ||
                    new File(base.getPath() + ".bak").exists())
                throw new IOException("Classifier snapshot could not be committed");

            dirty = false;
            File legacyBackup = getFile(context, true);
            if (legacyBackup.exists())
                Helper.secureDelete(legacyBackup);
        } finally {
            if (!finished)
                atomic.failWrite(stream);
        }
    }

    private static void writeModel(JsonWriter writer) throws IOException {
        writer.beginObject();
        writer.name("version").value(VERSION);
        writer.name("folders").beginArray();
        for (Map.Entry<Long, FolderStats> entry : model.folders.entrySet()) {
            FolderStats stats = entry.getValue();
            if (stats.size() == 0)
                continue;

            writer.beginObject();
            writer.name("account").value(stats.account);
            writer.name("folder").value(entry.getKey());
            if (stats.legacy != null) {
                writer.name("legacy").beginObject();
                writer.name("documents").value(stats.legacy.documents);
                writer.name("weight").value(stats.legacy.weight);
                writer.name("words").beginObject();
                for (Map.Entry<String, Integer> term : stats.legacy.words.entrySet())
                    writer.name(term.getKey()).value(term.getValue());
                writer.endObject();
                writer.endObject();
            }

            Map<String, Integer> index = new HashMap<>();
            writer.name("dictionary").beginArray();
            for (String word : stats.words.keySet()) {
                index.put(word, index.size());
                writer.value(word);
            }
            writer.endArray();

            writer.name("examples").beginArray();
            for (Map.Entry<Long, Example> example : stats.examples.entrySet()) {
                writer.beginArray();
                writer.value(example.getKey());
                writer.beginArray();
                for (WordCount word : example.getValue().words)
                    writer.value(index.get(word.word));
                writer.endArray();
                if (example.getValue().identity != null)
                    writer.value(example.getValue().identity);
                writer.endArray();
            }
            writer.endArray();
            writer.endObject();
        }
        writer.endArray();

        writer.name("classified").beginArray();
        for (Map.Entry<Long, Set<String>> account : model.classified.entrySet()) {
            writer.beginObject();
            writer.name("account").value(account.getKey());
            writer.name("messages").beginArray();
            for (String msgid : account.getValue())
                writer.value(msgid);
            writer.endArray();
            writer.endObject();
        }
        writer.endArray();

        writer.name("recovery").beginArray();
        for (Map.Entry<Long, Long> entry : model.recovery.entrySet()) {
            writer.beginArray();
            writer.value(entry.getKey());
            writer.value(entry.getValue());
            writer.endArray();
        }
        writer.endArray();
        writer.endObject();
    }

    private static void load(Context context) throws IOException {
        if (loaded)
            return;

        File base = getFile(context, false);
        File backup = getFile(context, true);
        boolean hadFile = hasSnapshot(context);
        Snapshot snapshot = null;
        boolean restored = false;
        try {
            try {
                // Acquisition failures propagate. Only a file that was opened can fail parsing.
                snapshot = readIfValid(new AtomicFile(base).openRead());
            } catch (FileNotFoundException ex) {
                if (base.exists() || new File(base.getPath() + ".bak").exists())
                    throw ex;
            }

            if (snapshot == null && backup.exists()) {
                snapshot = readIfValid(new FileInputStream(backup));
                restored = snapshot != null;
            }
        } catch (NewerVersionException ex) {
            Log.e(ex);
            newerVersion = true;
            loaded = true;
            return;
        }

        Model next = (snapshot == null ? new Model() : snapshot.data);
        if (snapshot == null && hadFile)
            scheduleRecovery(DB.getInstance(context), next, null);
        else if (snapshot != null && snapshot.version < VERSION)
            migrateLegacy(DB.getInstance(context), snapshot);

        model = next;
        dirty = restored || (snapshot == null ? hadFile : snapshot.version < VERSION);
        loaded = true;
    }

    private static Snapshot readIfValid(InputStream stream) throws NewerVersionException {
        try (JsonReader reader = new JsonReader(new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)))) {
            return readSnapshot(reader);
        } catch (NewerVersionException ex) {
            throw ex;
        } catch (IOException | IllegalStateException | NumberFormatException ex) {
            Log.e(ex);
            return null;
        }
    }

    private static Snapshot readSnapshot(JsonReader reader) throws IOException {
        Snapshot snapshot = new Snapshot();
        boolean folders = false;
        boolean legacy = false;
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "version":
                    snapshot.version = reader.nextInt();
                    if (snapshot.version > VERSION)
                        throw new NewerVersionException(snapshot.version);
                    break;
                case "folders":
                    reader.beginArray();
                    while (reader.hasNext())
                        readFolder(reader, snapshot.data);
                    reader.endArray();
                    folders = true;
                    break;
                case "messages":
                    readLegacyRows(reader, snapshot, false);
                    legacy = true;
                    break;
                case "words":
                    readLegacyRows(reader, snapshot, true);
                    legacy = true;
                    break;
                case "list":
                    reader.beginArray();
                    while (reader.hasNext())
                        snapshot.legacyDictionary.add(reader.nextString());
                    reader.endArray();
                    break;
                case "classified":
                    readClassified(reader, snapshot.data);
                    break;
                case "recovery":
                    reader.beginArray();
                    while (reader.hasNext()) {
                        reader.beginArray();
                        long folder = reader.nextLong();
                        long account = reader.nextLong();
                        reader.endArray();
                        snapshot.data.recovery.put(folder, account);
                    }
                    reader.endArray();
                    break;
                default:
                    reader.skipValue();
            }
        }
        reader.endObject();
        if (reader.peek() != JsonToken.END_DOCUMENT || snapshot.version < 0 ||
                (snapshot.version == VERSION ? !folders : !legacy))
            throw new IOException("Incomplete classifier snapshot");
        return snapshot;
    }

    private static void readFolder(JsonReader reader, Model destination) throws IOException {
        Long account = null;
        Long id = null;
        LegacyStats legacy = null;
        List<String> dictionary = new ArrayList<>();
        // Restore examples before attaching the prior, so restarting never consumes its weight.
        FolderStats stats = new FolderStats(-1);
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "account":
                    account = reader.nextLong();
                    break;
                case "folder":
                    id = reader.nextLong();
                    break;
                case "legacy":
                    legacy = readLegacyStats(reader);
                    break;
                case "dictionary":
                    reader.beginArray();
                    while (reader.hasNext())
                        dictionary.add(reader.nextString());
                    reader.endArray();
                    break;
                case "examples":
                    reader.beginArray();
                    while (reader.hasNext()) {
                        reader.beginArray();
                        long messageId = reader.nextLong();
                        Set<String> words = new LinkedHashSet<>();
                        reader.beginArray();
                        while (reader.hasNext()) {
                            int index = reader.nextInt();
                            if (index < 0 || index >= dictionary.size() || words.size() == MAX_WORDS)
                                throw new IOException("Invalid classifier word index");
                            words.add(dictionary.get(index));
                        }
                        reader.endArray();
                        String identity = (reader.hasNext() ? reader.nextString() : null);
                        reader.endArray();
                        if (!stats.add(messageId, identity, words))
                            throw new IOException("Invalid or duplicate classifier example");
                    }
                    reader.endArray();
                    break;
                default:
                    reader.skipValue();
            }
        }
        reader.endObject();

        if (account == null || id == null || destination.folders.containsKey(id))
            throw new IOException("Invalid classifier folder");

        stats.account = account;
        stats.legacy = legacy;
        if (stats.size() > 0)
            destination.folders.put(id, stats);
    }

    private static LegacyStats readLegacyStats(JsonReader reader) throws IOException {
        int documents = 0;
        int weight = 0;
        Map<String, Integer> words = new HashMap<>();
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "documents":
                    documents = reader.nextInt();
                    break;
                case "weight":
                    weight = reader.nextInt();
                    break;
                case "words":
                    reader.beginObject();
                    while (reader.hasNext())
                        words.put(reader.nextName(), reader.nextInt());
                    reader.endObject();
                    break;
                default:
                    reader.skipValue();
            }
        }
        reader.endObject();

        Iterator<Integer> iterator = words.values().iterator();
        while (iterator.hasNext()) {
            int count = iterator.next();
            if (count < 1 || count > documents)
                iterator.remove();
        }

        weight = Math.min(weight, Math.min(documents, MAX_LEGACY_WEIGHT));
        return (weight > 0 && !words.isEmpty() ? new LegacyStats(documents, weight, words) : null);
    }

    private static void readLegacyRows(JsonReader reader, Snapshot snapshot, boolean terms) throws IOException {
        reader.beginArray();
        while (reader.hasNext()) {
            Long account = null;
            String folder = null;
            String word = null;
            int count = 0;
            int duplicates = 0;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "account":
                        account = reader.nextLong();
                        break;
                    case "class":
                        folder = reader.nextString();
                        break;
                    case "word":
                        word = reader.nextString();
                        break;
                    case "count":
                        count = reader.nextInt();
                        break;
                    case "dup":
                        duplicates = reader.nextInt();
                        break;
                    default:
                        reader.skipValue();
                }
            }
            reader.endObject();

            if (account == null || folder == null)
                continue;

            Map<String, LegacyRows> folders = snapshot.legacy.get(account);
            if (folders == null) {
                folders = new HashMap<>();
                snapshot.legacy.put(account, folders);
            }
            LegacyRows rows = folders.get(folder);
            if (rows == null) {
                rows = new LegacyRows();
                folders.put(folder, rows);
            }

            if (!terms)
                rows.documents = count;
            else if (word != null && duplicates >= 0 && count > duplicates)
                rows.words.put(word, count - duplicates);
        }
        reader.endArray();
    }

    private static void readClassified(JsonReader reader, Model model) throws IOException {
        reader.beginArray();
        while (reader.hasNext()) {
            Long account = null;
            Set<String> msgids = new LinkedHashSet<>();
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "account":
                        account = reader.nextLong();
                        break;
                    case "messages":
                        reader.beginArray();
                        while (reader.hasNext())
                            msgids.add(reader.nextString());
                        reader.endArray();
                        break;
                    default:
                        reader.skipValue();
                }
            }
            reader.endObject();
            if (account != null && !msgids.isEmpty())
                model.classified.put(account, msgids);
        }
        reader.endArray();
    }

    private static void migrateLegacy(DB db, Snapshot snapshot) {
        Set<Long> unresolvedAccounts = new LinkedHashSet<>();
        for (Map.Entry<Long, Map<String, LegacyRows>> account : snapshot.legacy.entrySet())
            for (Map.Entry<String, LegacyRows> folder : account.getValue().entrySet()) {
                LegacyRows rows = folder.getValue();
                EntityFolder target = db.folder().getFolderByName(account.getKey(), folder.getKey());
                Long folderId = (target == null ? null : target.id);
                if (folderId == null) {
                    if (rows.documents > 0 || !rows.words.isEmpty())
                        unresolvedAccounts.add(account.getKey());
                    continue;
                }
                if (!isTrainingFolder(target, account.getKey()))
                    continue;

                Map<String, Integer> words = new HashMap<>();
                for (Map.Entry<String, Integer> entry : rows.words.entrySet()) {
                    if (entry.getValue() > rows.documents)
                        continue;

                    String term = entry.getKey();
                    if (snapshot.version == 4) {
                        int index;
                        try {
                            index = Integer.parseInt(term);
                        } catch (NumberFormatException ex) {
                            continue;
                        }
                        if (index < 0 || index >= snapshot.legacyDictionary.size())
                            continue;
                        term = snapshot.legacyDictionary.get(index);
                    }

                    String normalized = normalizeWord(term);
                    if (normalized != null) {
                        Integer old = words.get(normalized);
                        // Overlap between old spelling variants is unknown.
                        if (old == null || old < entry.getValue())
                            words.put(normalized, entry.getValue());
                    }
                }

                if (words.isEmpty()) {
                    if (rows.documents != 0 || !rows.words.isEmpty())
                        snapshot.data.recovery.put(folderId, account.getKey());
                } else {
                    FolderStats stats = new FolderStats(account.getKey());
                    stats.legacy = new LegacyStats(rows.documents,
                            Math.min(rows.documents, MAX_LEGACY_WEIGHT), words);
                    snapshot.data.folders.put(folderId, stats);
                }
            }
        if (!unresolvedAccounts.isEmpty())
            scheduleRecovery(db, snapshot.data, unresolvedAccounts);
    }

    private static class Model {
        final Map<Long, FolderStats> folders = new LinkedHashMap<>();
        final Map<Long, Set<String>> classified = new HashMap<>();
        final Map<Long, Long> recovery = new LinkedHashMap<>();
    }

    private static class Snapshot {
        int version;
        final Model data = new Model();
        final Map<Long, Map<String, LegacyRows>> legacy = new HashMap<>();
        final List<String> legacyDictionary = new ArrayList<>();
    }

    private static class NewerVersionException extends IOException {
        private static final long serialVersionUID = 1L;

        NewerVersionException(int version) {
            super("Classifier snapshot version " + version + " is newer than " + VERSION);
        }
    }

    private static class LegacyRows {
        int documents;
        final Map<String, Integer> words = new HashMap<>();
    }

    private static class LegacyStats {
        final int documents;
        final Map<String, Integer> words;
        int weight;

        LegacyStats(int documents, int weight, Map<String, Integer> words) {
            this.documents = documents;
            this.weight = weight;
            this.words = words;
        }
    }

    private static class FolderStats {
        long account;
        final TreeMap<Long, Example> examples = new TreeMap<>();
        final Map<String, Long> serverIds = new HashMap<>();
        final Map<String, WordCount> words = new HashMap<>();
        LegacyStats legacy;

        FolderStats(long account) {
            this.account = account;
        }

        int size() {
            return examples.size() + (legacy == null ? 0 : legacy.weight);
        }

        double score(Set<String> query) {
            double occurrences = 0;
            for (String term : query) {
                WordCount current = words.get(term);
                if (current != null)
                    occurrences += current.documents;
                if (legacy != null) {
                    Integer old = legacy.words.get(term);
                    if (old != null)
                        occurrences += legacy.weight * (old / (double) legacy.documents);
                }
            }
            return occurrences / size() / query.size();
        }

        boolean contains(long messageId, String identity) {
            return examples.containsKey(messageId) || (identity != null && serverIds.containsKey(identity));
        }

        boolean link(long messageId, String identity) {
            if (identity == null)
                return false;

            Long previous = serverIds.get(identity);
            Example example = examples.get(messageId);
            if (example != null) {
                if (Objects.equals(example.identity, identity) || (previous != null && previous != messageId))
                    return false;
                if (example.identity != null)
                    serverIds.remove(example.identity);
                example.identity = identity;
            } else {
                // A resync can give a server message a new local row ID.
                if (previous == null || previous >= messageId)
                    return false;
                examples.put(messageId, examples.remove(previous));
            }
            serverIds.put(identity, messageId);
            return true;
        }

        boolean add(long messageId, String identity, Set<String> terms) {
            if (terms.isEmpty() || contains(messageId, identity))
                return false;
            if (examples.size() >= MAX_EXAMPLES_PER_FOLDER) {
                long first = examples.firstKey();
                if (messageId < first)
                    return false;
                remove(first);
            }

            List<WordCount> example = new ArrayList<>(terms.size());
            for (String term : terms) {
                WordCount count = words.get(term);
                if (count == null) {
                    count = new WordCount(term);
                    words.put(term, count);
                }
                count.documents++;
                example.add(count);
            }
            examples.put(messageId, new Example(identity, example));
            if (identity != null)
                serverIds.put(identity, messageId);

            // The old statistics act as a prior. Each new example replaces one unit
            // of that prior without treating old aggregate counts as known messages.
            if (legacy != null && --legacy.weight == 0)
                legacy = null;
            return true;
        }

        boolean remove(long messageId) {
            Example example = examples.remove(messageId);
            if (example == null)
                return false;

            if (example.identity != null)
                serverIds.remove(example.identity);
            for (WordCount count : example.words)
                if (--count.documents == 0)
                    words.remove(count.word);
            return true;
        }
    }

    private static class Example {
        String identity;
        final List<WordCount> words;

        Example(String identity, List<WordCount> words) {
            this.identity = identity;
            this.words = words;
        }
    }

    private static class WordCount {
        final String word;
        int documents;

        WordCount(String word) {
            this.word = word;
        }
    }
}
