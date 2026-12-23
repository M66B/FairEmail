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
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.mail.Address;
import javax.mail.internet.InternetAddress;

public class MessageClassifier {
    private static boolean loaded = false;
    private static boolean dirty = false;
    private static boolean newerVersion = false;
    private static final Map<Long, Map<String, LinkedHashMap<Long, List<Integer>>>> classMessages = new HashMap<>();
    private static final Map<Long, Map<Integer, Map<String, Frequency>>> wordClassFrequency = new HashMap<>();
    private static final Map<String, Integer> wordIndex = new LinkedHashMap<>();

    private static final int VERSION = 5;
    private static final int MAX_WORDS = 1000;
    private static final int MAX_MESSAGES_PER_CLASS = 256;
    private static final int MIN_MESSAGES_PER_CLASS = 3;

    static synchronized void classify(EntityMessage message, EntityFolder folder, boolean added, Context context) {
        try {
            Long account = folder.account;
            Long id = message.id;
            if (account == null || id == null || !Objects.equals(message.account, account))
                return;

            if (!added) {
                load(context);
                forget(account, folder.name, id);
                return;
            }

            if (!isEnabled(context))
                return;

            if (!folder.auto_classify_source)
                return;

            if (message.ui_hide)
                return;

            long start = new Date().getTime();

            load(context);
            Map<Long, List<Integer>> examples = getExamples(account, folder.name);
            if (newerVersion || (examples != null && examples.containsKey(id)))
                return;

            List<String> texts = getTexts(message, context);
            if (texts.isEmpty())
                return;

            State state = new State();
            String classified = classify(message, folder.name, texts, state, context);
            if (state.wordCount == 0)
                return;

            // Score before adding this message to its source folder.
            remember(account, folder.name, id, state.words);

            boolean notJunk = message.isNotJunk(context);

            long elapsed = new Date().getTime() - start;
            EntityLog.log(context, EntityLog.Type.Classification, message,
                    "Classifier" +
                            " folder=" + folder.account + ":" + folder.name + ":" + folder.type +
                            " message=" + message.id + "/" + !TextUtils.isEmpty(message.msgid) +
                            " keyword=" + message.hasKeyword(MessageHelper.FLAG_CLASSIFIED) +
                            " filtered=" + message.hasKeyword(MessageHelper.FLAG_FILTERED) +
                            " notJunk=" + notJunk +
                            "@" + new Date(message.received) +
                            ":" + message.subject +
                            " class=" + classified +
                            " re=" + message.auto_classified +
                            " elapsed=" + elapsed);

            // Auto classify message
            if (classified != null &&
                    !classified.equals(folder.name) &&
                    !TextUtils.isEmpty(message.msgid) &&
                    !message.hasKeyword(MessageHelper.FLAG_CLASSIFIED) &&
                    (!message.hasKeyword(MessageHelper.FLAG_FILTERED) || BuildConfig.DEBUG) &&
                    !EntityFolder.JUNK.equals(folder.type)) {
                boolean pro = ActivityBilling.isPro(context);

                DB db = DB.getInstance(context);
                try {
                    db.beginTransaction();

                    EntityFolder dest = db.folder().getFolderByName(folder.account, classified);
                    if (dest != null && dest.auto_classify_target &&
                            (pro || EntityFolder.JUNK.equals(dest.type)) &&
                            (!EntityFolder.JUNK.equals(dest.type) || !notJunk)) {
                        EntityOperation.queue(context, message, EntityOperation.KEYWORD, MessageHelper.FLAG_CLASSIFIED, true);
                        EntityOperation.queue(context, message, EntityOperation.MOVE, dest.id, false, true);
                        message.ui_hide = true;
                    }

                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
        } catch (Throwable ex) {
            Log.e(ex);
        }
    }

    @NonNull
    private static List<String> getTexts(@NonNull EntityMessage message, @NonNull Context context) throws IOException {
        List<String> texts = new ArrayList<>();

        File file = message.getFile(context);
        if (!file.exists())
            return texts;

        List<Address> addresses = new ArrayList<>();
        if (message.from != null)
            addresses.addAll(Arrays.asList(message.from));
        if (message.to != null)
            addresses.addAll(Arrays.asList(message.to));
        if (message.cc != null)
            addresses.addAll(Arrays.asList(message.cc));
        if (message.bcc != null)
            addresses.addAll(Arrays.asList(message.bcc));
        if (message.reply != null)
            addresses.addAll(Arrays.asList(message.reply));
        if (message.return_path != null)
            addresses.addAll(Arrays.asList(message.return_path));

        for (Address address : addresses) {
            String email = ((InternetAddress) address).getAddress();
            String name = ((InternetAddress) address).getPersonal();
            if (!TextUtils.isEmpty(email))
                texts.add(email);
            if (!TextUtils.isEmpty(name))
                texts.add(name);
        }

        if (message.subject != null)
            texts.add(message.subject);

        String text = HtmlHelper.getFullText(context, file);
        if (text != null)
            texts.add(text);

        return texts;
    }

    private static String classify(EntityMessage message, String currentClass, List<String> texts, State state, Context context) {
        DB db = DB.getInstance(context);
        removeInvalidClasses(db, message.account);

        Log.i("Classifier texts=" + texts.size());
        for (String text : texts) {
            // First word
            processWord(message.account, null, state);

            // Process words
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                java.text.BreakIterator boundary = java.text.BreakIterator.getWordInstance();
                boundary.setText(text);
                int start = boundary.first();
                for (int end = boundary.next(); end != java.text.BreakIterator.DONE; end = boundary.next()) {
                    String word = text.substring(start, end);
                    processWord(message.account, word, state);
                    if (state.wordCount >= MAX_WORDS)
                        break;
                    start = end;
                }
            } else {
                // The ICU break iterator works better for Chinese texts
                android.icu.text.BreakIterator boundary = android.icu.text.BreakIterator.getWordInstance();
                boundary.setText(text);
                int start = boundary.first();
                for (int end = boundary.next(); end != android.icu.text.BreakIterator.DONE; end = boundary.next()) {
                    String word = text.substring(start, end);
                    processWord(message.account, word, state);
                    if (state.wordCount >= MAX_WORDS)
                        break;
                    start = end;
                }
            }
            if (state.wordCount >= MAX_WORDS)
                break;
        }

        processWord(message.account, null, state);

        Map<String, LinkedHashMap<Long, List<Integer>>> classes = classMessages.get(message.account);
        if (state.wordCount == 0 || classes == null || classes.isEmpty())
            return null;

        // Calculate chance per class
        List<Chance> chances = new ArrayList<>();
        for (Map.Entry<String, LinkedHashMap<Long, List<Integer>>> entry : classes.entrySet()) {
            Stat stat = state.classStats.get(entry.getKey());
            int count = entry.getValue().size();
            double chance = (stat == null ? 0 : stat.totalFrequency / count / state.wordCount);
            Chance c = new Chance(entry.getKey(), chance);
            chances.add(c);
            if (stat != null)
                EntityLog.log(context, EntityLog.Type.Classification, message,
                        "Classifier " + c +
                                " frequency=" + (Math.round(stat.totalFrequency * 100.0) / 100.0) + "/" + count + " msgs" +
                                " matched=" + stat.matchedWords + "/" + state.wordCount + " words");
        }

        if (BuildConfig.DEBUG) {
            StringBuilder sb = new StringBuilder();
            for (Integer word : state.words) {
                if (sb.length() > 0)
                    sb.append(", ");
                sb.append(getWord(word));
            }
            Log.i("Classifier words=" + state.words.size() + " " + sb);
        }

        // Sort classes by chance
        Collections.sort(chances, new Comparator<Chance>() {
            @Override
            public int compare(Chance c1, Chance c2) {
                return -c1.chance.compareTo(c2.chance);
            }
        });

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        double class_min_chance = prefs.getInt("class_min_probability", 15) / 100.0;
        double class_min_difference = prefs.getInt("class_min_difference", 50) / 100.0;

        // Special case: pick first best target class
        if (class_min_difference == 0) {
            for (Chance chance : chances)
                if (chance.chance > class_min_chance && classes.get(chance.clazz).size() >= MIN_MESSAGES_PER_CLASS) {
                    EntityFolder target = db.folder().getFolderByName(message.account, chance.clazz);
                    if (target != null && target.auto_classify_target) {
                        Log.i("Classifier current=" + currentClass + " classified=" + chance.clazz);
                        return chance.clazz;
                    }
                }
            return null;
        }

        if (chances.size() <= 1)
            return null;

        // Select best class
        String classification = null;
        double c0 = chances.get(0).chance;
        double c1 = chances.get(1).chance;
        double threshold = c0 * (1.0 - class_min_difference);
        if (c0 > class_min_chance && c1 < threshold &&
                classes.get(chances.get(0).clazz).size() >= MIN_MESSAGES_PER_CLASS)
            classification = chances.get(0).clazz;

        Log.i("Classifier current=" + currentClass +
                " c0=" + Math.round(c0 * 100 * 100) / 100.0 + ">" + Math.round(class_min_chance * 100) + "%" +
                " c1=" + Math.round(c1 * 100 * 100) / 100.0 + "<" + Math.round(threshold * 100 * 100) / 100.0 + "%" +
                " (" + Math.round(class_min_difference * 100) + "%)" +
                " classified=" + classification);

        return classification;
    }

    private static void processWord(long account, String word, State state) {
        if (word != null) {
            word = word.trim().toLowerCase();
            if (word.length() < 2 || word.matches(".*\\d.*"))
                return;
        }

        _processWord(account, word == null ? null : getWordIndex(word), state);
    }

    private static void _processWord(long account, Integer word, State state) {
        if (word == null && !state.words.isEmpty() && state.words.get(state.words.size() - 1) == null)
            return;

        state.words.add(word);
        if (word != null)
            state.wordCount++;

        if (state.words.size() < 3)
            return;

        Integer before = state.words.get(state.words.size() - 3);
        Integer current = state.words.get(state.words.size() - 2);
        Integer after = state.words.get(state.words.size() - 1);

        if (current == null)
            return;

        Map<Integer, Map<String, Frequency>> frequencies = wordClassFrequency.get(account);
        Map<String, Frequency> classFrequency = (frequencies == null ? null : frequencies.get(current));
        if (classFrequency == null)
            return;

        for (String clazz : classFrequency.keySet()) {
            Frequency frequency = classFrequency.get(clazz);
            if (frequency.count <= 0)
                continue;

            Stat stat = state.classStats.get(clazz);
            if (stat == null) {
                stat = new Stat();
                state.classStats.put(clazz, stat);
            }

            double weight = 1.0;
            int maximum = 1;
            if (before != null) {
                Integer b = frequency.before.get(before);
                weight += (b == null ? 0 : 2.0 * b / frequency.count);
                maximum += 2;
            }
            if (after != null) {
                Integer a = frequency.after.get(after);
                weight += (a == null ? 0 : 2.0 * a / frequency.count);
                maximum += 2;
            }
            double f = (frequency.count - frequency.duplicates) * weight / maximum;

            stat.totalFrequency += f;
            stat.matchedWords++;
        }
    }

    private static int getWordIndex(String word) {
        Integer index = wordIndex.get(word);
        if (index == null) {
            index = wordIndex.size();
            wordIndex.put(word, index);
        }
        return index;
    }

    private static String getWord(Integer index) {
        if (index == null)
            return "<null>";
        if (index < 0 || index >= wordIndex.size())
            return "<" + index + ">";
        return new ArrayList<>(wordIndex.keySet()).get(index);
    }

    private static Map<Long, List<Integer>> getExamples(long account, String clazz) {
        Map<String, LinkedHashMap<Long, List<Integer>>> classes = classMessages.get(account);
        return (classes == null ? null : classes.get(clazz));
    }

    private static void remember(long account, String clazz, long id, List<Integer> words) {
        Map<String, LinkedHashMap<Long, List<Integer>>> classes = classMessages.get(account);
        if (classes == null) {
            classes = new HashMap<>();
            classMessages.put(account, classes);
            wordClassFrequency.put(account, new HashMap<>());
        }

        LinkedHashMap<Long, List<Integer>> examples = classes.get(clazz);
        if (examples == null) {
            examples = new LinkedHashMap<>();
            classes.put(clazz, examples);
        }

        // Evict whole examples so their word and neighbour counts stay reversible.
        if (examples.size() == MAX_MESSAGES_PER_CLASS) {
            Iterator<List<Integer>> iterator = examples.values().iterator();
            updateFrequencies(account, clazz, iterator.next(), -1);
            iterator.remove();
        }
        updateFrequencies(account, clazz, words, 1);
        examples.put(id, words);
        dirty = true;
    }

    private static void forget(long account, String clazz, long id) {
        Map<Long, List<Integer>> examples = getExamples(account, clazz);
        List<Integer> words = (examples == null ? null : examples.remove(id));
        if (words == null)
            return;

        updateFrequencies(account, clazz, words, -1);
        if (examples.isEmpty())
            classMessages.get(account).remove(clazz);
        dirty = true;
    }

    private static void removeInvalidClasses(DB db, long account) {
        Map<String, LinkedHashMap<Long, List<Integer>>> classes = classMessages.get(account);
        if (classes == null)
            return;

        Iterator<String> iterator = classes.keySet().iterator();
        while (iterator.hasNext()) {
            String clazz = iterator.next();
            EntityFolder folder = db.folder().getFolderByName(account, clazz);
            if (folder != null && folder.auto_classify_source)
                continue;

            iterator.remove();
            Iterator<Map<String, Frequency>> words = wordClassFrequency.get(account).values().iterator();
            while (words.hasNext()) {
                Map<String, Frequency> frequencies = words.next();
                frequencies.remove(clazz);
                if (frequencies.isEmpty())
                    words.remove();
            }
            dirty = true;
        }

        if (classes.isEmpty()) {
            classMessages.remove(account);
            wordClassFrequency.remove(account);
        }
    }

    private static void updateFrequencies(long account, String clazz, List<Integer> words, int delta) {
        Map<Integer, Map<String, Frequency>> accountFrequencies = wordClassFrequency.get(account);
        Set<Integer> seen = new HashSet<>();
        for (int i = 1; i < words.size() - 1; i++) {
            Integer current = words.get(i);
            if (current == null)
                continue;

            boolean duplicate = !seen.add(current);
            Map<String, Frequency> classFrequency = accountFrequencies.get(current);
            if (classFrequency == null) {
                if (delta < 0)
                    continue;
                classFrequency = new HashMap<>();
                accountFrequencies.put(current, classFrequency);
            }

            Frequency frequency = classFrequency.get(clazz);
            if (frequency == null) {
                if (delta < 0)
                    continue;
                frequency = new Frequency();
                classFrequency.put(clazz, frequency);
            }
            frequency.add(words.get(i - 1), words.get(i + 1), delta, duplicate);
            if (frequency.count == 0) {
                classFrequency.remove(clazz);
                if (classFrequency.isEmpty())
                    accountFrequencies.remove(current);
            }
        }
    }

    static synchronized void save(@NonNull Context context) throws IOException {
        if (!dirty || newerVersion)
            return;

        File file = getFile(context, false);
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream stream = atomic.startWrite();
        boolean finished = false;
        try {
            // AtomicFile closes the stream in finishWrite or failWrite.
            JsonWriter writer = new JsonWriter(new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8)));
            writeModel(writer);
            writer.flush();
            stream.getFD().sync();
            atomic.finishWrite(stream);
            finished = true;

            if (!file.isFile() || new File(file.getPath() + ".new").exists() ||
                    new File(file.getPath() + ".bak").exists())
                throw new IOException("Classifier snapshot could not be committed");

            dirty = false;
            File backup = getFile(context, true);
            if (backup.exists())
                Helper.secureDelete(backup);
        } finally {
            if (!finished)
                atomic.failWrite(stream);
        }
    }

    private static void writeModel(JsonWriter writer) throws IOException {
        // Persist the examples and rebuild the derived frequencies when loading.
        Set<Integer> usedWords = new HashSet<>();
        for (Map<Integer, Map<String, Frequency>> frequencies : wordClassFrequency.values())
            usedWords.addAll(frequencies.keySet());

        writer.beginObject();
        writer.name("version").value(VERSION);
        writer.name("list").beginArray();
        Map<Integer, Integer> indices = new HashMap<>();
        for (Map.Entry<String, Integer> entry : wordIndex.entrySet())
            if (usedWords.contains(entry.getValue())) {
                indices.put(entry.getValue(), indices.size());
                writer.value(entry.getKey());
            }
        writer.endArray();

        writer.name("training").beginArray();
        for (Map.Entry<Long, Map<String, LinkedHashMap<Long, List<Integer>>>> account : classMessages.entrySet())
            for (Map.Entry<String, LinkedHashMap<Long, List<Integer>>> clazz : account.getValue().entrySet())
                for (Map.Entry<Long, List<Integer>> example : clazz.getValue().entrySet()) {
                    writer.beginArray();
                    writer.value(account.getKey()).value(clazz.getKey()).value(example.getKey());
                    writer.beginArray();
                    for (Integer word : example.getValue())
                        if (word == null)
                            writer.nullValue();
                        else
                            writer.value(indices.get(word));
                    writer.endArray();
                    writer.endArray();
                }
        writer.endArray();
        writer.endObject();
    }

    private static void load(@NonNull Context context) throws IOException {
        if (loaded)
            return;

        File file = getFile(context, false);
        FileInputStream stream;
        try {
            stream = new AtomicFile(file).openRead();
        } catch (FileNotFoundException ex) {
            if (file.exists() || new File(file.getPath() + ".bak").exists())
                throw ex;
            loaded = true;
            dirty = getFile(context, true).exists();
            return;
        }

        try (JsonReader reader = new JsonReader(new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)))) {
            reader.beginObject();
            int version = (reader.hasNext() && "version".equals(reader.nextName()) ? reader.nextInt() : 0);
            if (version == VERSION) {
                readModel(reader);
                dirty = false;
            } else {
                // Older snapshots contain totals rather than reversible examples.
                newerVersion = (version > VERSION);
                dirty = !newerVersion;
                Log.i("Classifier snapshot version=" + version + " current=" + VERSION);
            }
            loaded = true;
        } catch (IOException | IllegalStateException | NumberFormatException ex) {
            Log.e(ex);
            clear(context);
        }
    }

    private static void readModel(JsonReader reader) throws IOException {
        if (!"list".equals(reader.nextName()))
            throw new IOException("Missing classifier dictionary");

        reader.beginArray();
        while (reader.hasNext())
            if (wordIndex.put(reader.nextString(), wordIndex.size()) != null)
                throw new IOException("Duplicate classifier dictionary word");
        reader.endArray();

        if (!"training".equals(reader.nextName()))
            throw new IOException("Missing classifier examples");

        reader.beginArray();
        while (reader.hasNext()) {
            reader.beginArray();
            long account = reader.nextLong();
            String clazz = reader.nextString();
            long id = reader.nextLong();
            List<Integer> words = new ArrayList<>();
            int count = 0;
            reader.beginArray();
            while (reader.hasNext()) {
                if (reader.peek() == JsonToken.NULL) {
                    reader.nextNull();
                    if (!words.isEmpty() && words.get(words.size() - 1) == null)
                        throw new IOException("Duplicate classifier word boundary");
                    words.add(null);
                } else {
                    int word = reader.nextInt();
                    if (word < 0 || word >= wordIndex.size() || ++count > MAX_WORDS)
                        throw new IOException("Invalid classifier word index");
                    words.add(word);
                }
            }
            reader.endArray();
            reader.endArray();

            Map<Long, List<Integer>> examples = getExamples(account, clazz);
            if (count == 0 || words.get(0) != null || words.get(words.size() - 1) != null ||
                    (examples != null && (examples.containsKey(id) || examples.size() >= MAX_MESSAGES_PER_CLASS)))
                throw new IOException("Invalid classifier example");
            remember(account, clazz, id, words);
        }
        reader.endArray();
        reader.endObject();
        if (reader.peek() != JsonToken.END_DOCUMENT)
            throw new IOException("Unexpected data after classifier snapshot");
    }

    static synchronized void cleanup(@NonNull Context context) {
        try {
            load(context);
            if (!classMessages.isEmpty()) {
                DB db = DB.getInstance(context);
                for (long account : new ArrayList<>(classMessages.keySet()))
                    removeInvalidClasses(db, account);
            }
            save(context);
        } catch (Throwable ex) {
            Log.e(ex);
        }
    }

    static synchronized void clear(@NonNull Context context) {
        classMessages.clear();
        wordClassFrequency.clear();
        wordIndex.clear();
        loaded = true;
        newerVersion = false;
        dirty = true;
        Log.i("Classifier data cleared");
    }

    static boolean isEnabled(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("classification", false);
    }

    static File getFile(@NonNull Context context, boolean backup) {
        return new File(context.getFilesDir(),
                backup ? "classifier.backup" : "classifier.json");
    }

    static long getSize(Context context) {
        try {
            return getFile(context, false).length();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static class State {
        private final List<Integer> words = new ArrayList<>();
        private final Map<String, Stat> classStats = new HashMap<>();
        private int wordCount;
    }

    private static class Frequency {
        private int count = 0;
        private int duplicates = 0;
        private Map<Integer, Integer> before = new HashMap<>();
        private Map<Integer, Integer> after = new HashMap<>();

        private void add(Integer b, Integer a, int c, boolean duplicate) {
            if (count + c < 0)
                return;

            count += c;

            if (duplicate)
                duplicates += c;

            updateNeighbour(before, b, c);
            updateNeighbour(after, a, c);
        }

        private static void updateNeighbour(Map<Integer, Integer> neighbours, Integer word, int delta) {
            if (word == null)
                return;
            Integer old = neighbours.get(word);
            int count = (old == null ? 0 : old) + delta;
            if (count == 0)
                neighbours.remove(word);
            else
                neighbours.put(word, count);
        }
    }

    private static class Stat {
        private int matchedWords = 0;
        private double totalFrequency = 0;
    }

    private static class Chance {
        private String clazz;
        private Double chance;

        private Chance(String clazz, Double chance) {
            this.clazz = clazz;
            this.chance = chance;
        }

        @NonNull
        @Override
        public String toString() {
            return clazz + "=" + Math.round(chance * 100.0 * 100.0) / 100.0 + "%";
        }
    }
}
