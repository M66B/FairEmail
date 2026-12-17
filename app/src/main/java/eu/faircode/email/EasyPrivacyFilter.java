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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

// Matches network filters for image requests and clicked links in email. Rules requiring a web page origin,
// regular-expression filters and non-network filters cannot safely be applied here.
final class EasyPrivacyFilter {
    private static final int MAX_LINES = 100000;
    private static final int MAX_URL_LENGTH = 8192;
    private static final int BLOCK = 1;
    private static final int EXCEPTION = 2;
    private static final int IMPORTANT = 4;
    private static final int IMAGE = 1;
    private static final int DOCUMENT = 2;

    private final Map<String, List<Rule>> hosts = new HashMap<>();
    private final Map<String, List<Rule>> tokens = new HashMap<>();
    private final List<Rule> unindexed = new ArrayList<>();

    static EasyPrivacyFilter parse(Reader source) throws IOException {
        EasyPrivacyFilter filter = new EasyPrivacyFilter();
        BufferedReader reader = new BufferedReader(source);
        String header = reader.readLine();
        if (header == null || !header.startsWith("[Adblock Plus "))
            throw new IOException("Invalid EasyPrivacy header");

        boolean title = false;
        int count = 0;
        int lines = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            if (++lines > MAX_LINES)
                throw new IOException("EasyPrivacy has too many rules");
            if (line.startsWith("! Title: EasyPrivacy"))
                title = true;

            Rule rule = Rule.parse(line);
            if (rule == null)
                continue;

            count++;
            if (rule.host != null)
                add(filter.hosts, rule.host, rule);
            else {
                String token = rule.token();
                if (token == null)
                    filter.unindexed.add(rule);
                else
                    add(filter.tokens, token, rule);
            }
        }

        Log.i("EasyPrivacy rules=" + count);

        if (!title || count == 0)
            throw new IOException("Invalid EasyPrivacy list");
        return filter;
    }

    boolean blocks(String url, String host) {
        return blocks(url, host, IMAGE);
    }

    boolean blocksLink(String url, String host) {
        return blocks(url, host, DOCUMENT);
    }

    private boolean blocks(String url, String host, int type) {
        if (url == null || host == null || url.length() > MAX_URL_LENGTH || !UriHelper.isHyperLink(url))
            return false;

        String domain = host.toLowerCase(Locale.ROOT);
        String tail = authorityTail(url);
        if (tail == null)
            return false;

        int result = 0;
        while (true) {
            result |= match(hosts.get(domain), url, tail, type);
            int dot = domain.indexOf('.');
            if (dot < 0)
                break;
            domain = domain.substring(dot + 1);
        }

        result |= match(unindexed, url, tail, type);
        String lower = url.toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i + 4 <= lower.length(); i++) {
            String token = lower.substring(i, i + 4);
            if (seen.add(token))
                result |= match(tokens.get(token), url, tail, type);
        }
        return (result & IMPORTANT) != 0 ||
                ((result & BLOCK) != 0 && (result & EXCEPTION) == 0);
    }

    private static void add(Map<String, List<Rule>> index, String key, Rule rule) {
        List<Rule> rules = index.get(key);
        if (rules == null) {
            rules = new ArrayList<>();
            index.put(key, rules);
        }
        rules.add(rule);
    }

    private static int match(List<Rule> rules, String url, String tail, int type) {
        int result = 0;
        if (rules != null)
            for (Rule rule : rules)
                if ((rule.types & type) != 0 && rule.matches(rule.host == null ? url : tail))
                    result |= rule.exception ? EXCEPTION :
                            (rule.important ? BLOCK | IMPORTANT : BLOCK);
        return result;
    }

    private static String authorityTail(String url) {
        int start = url.indexOf("://") + 3;
        int end = url.length();
        for (int i = start; i < url.length(); i++)
            if (url.charAt(i) == '/' || url.charAt(i) == '?' || url.charAt(i) == '#') {
                end = i;
                break;
            }
        String authority = url.substring(start, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0)
            authority = authority.substring(at + 1);
        int colon = authority.lastIndexOf(':');
        if (colon >= 0 && authority.indexOf(']') < colon)
            return authority.substring(colon) + url.substring(end);
        return url.substring(end);
    }

    private static final class Rule {
        final String pattern;
        final String host;
        final int types;
        final boolean exception;
        final boolean important;
        final boolean matchCase;
        private volatile Pattern regex;

        private Rule(String pattern, String host, int types,
                     boolean exception, boolean important, boolean matchCase) {
            this.pattern = pattern;
            this.host = host;
            this.types = types;
            this.exception = exception;
            this.important = important;
            this.matchCase = matchCase;
        }

        static Rule parse(String line) {
            if (line.isEmpty() || line.length() > 4096 || line.startsWith("!") ||
                    line.startsWith("[") || line.contains("##") || line.contains("#@#") ||
                    line.contains("#?#") || line.contains("#$#") || line.contains("#%#"))
                return null;

            boolean exception = line.startsWith("@@");
            if (exception)
                line = line.substring(2);

            int dollar = line.indexOf('$');
            String expression = dollar < 0 ? line : line.substring(0, dollar);
            if (expression.isEmpty() ||
                    (expression.startsWith("/") && expression.endsWith("/") && expression.length() > 1))
                return null; // No regular-expression filters: they can be expensive on the UI thread.

            boolean image = false;
            boolean document = false;
            boolean positiveType = false;
            boolean negativeImage = false;
            boolean negativeDocument = false;
            boolean thirdParty = false;
            boolean firstParty = false;
            boolean important = false;
            boolean matchCase = false;
            if (dollar >= 0)
                for (String option : line.substring(dollar + 1).split(",")) {
                    switch (option) {
                        case "image":
                            image = true;
                            break;
                        case "document":
                            document = true;
                            break;
                        case "script":
                        case "stylesheet":
                        case "object":
                        case "subdocument":
                        case "xmlhttprequest":
                        case "ping":
                        case "websocket":
                        case "font":
                        case "media":
                        case "other":
                        case "popup":
                            positiveType = true;
                            break;
                        case "~image":
                            negativeImage = true;
                            break;
                        case "~document":
                            negativeDocument = true;
                            break;
                        case "~script":
                        case "~stylesheet":
                        case "~object":
                        case "~subdocument":
                        case "~xmlhttprequest":
                        case "~ping":
                        case "~websocket":
                        case "~font":
                        case "~media":
                        case "~other":
                        case "~popup":
                            break;
                        case "third-party":
                            // An email has no web page origin; remote images are external requests.
                            thirdParty = true;
                            break;
                        case "~third-party":
                            // There is no reliable first-party origin for an email message.
                            firstParty = true;
                            break;
                        case "important":
                            important = true;
                            break;
                        case "match-case":
                            matchCase = true;
                            break;
                        default:
                            return null; // Includes domain=, redirect, badfilter, etc.
                    }
                }
            int types = (image || document || positiveType)
                    ? (image ? IMAGE : 0) | (document ? DOCUMENT : 0)
                    : IMAGE | DOCUMENT;
            if (negativeImage)
                types &= ~IMAGE;
            if (negativeDocument || thirdParty)
                types &= ~DOCUMENT;
            if (firstParty || types == 0)
                return null;

            String host = null;
            if (expression.startsWith("||")) {
                int end = 2;
                while (end < expression.length() &&
                        "/^|*?:#".indexOf(expression.charAt(end)) < 0)
                    end++;
                String name = expression.substring(2, end);
                if (!name.isEmpty() && name.indexOf('[') < 0 && name.indexOf(']') < 0 &&
                        !name.startsWith(".") && end > 2 &&
                        (end == expression.length() || expression.charAt(end) != '*')) {
                    host = name.toLowerCase(Locale.ROOT);
                    expression = expression.substring(end);
                }
            }

            return new Rule(expression, host, types, exception, important, matchCase);
        }

        String token() {
            String longest = "";
            StringBuilder segment = new StringBuilder();
            for (int i = 0; i <= pattern.length(); i++) {
                char c = (i == pattern.length() ? '*' : pattern.charAt(i));
                if (c == '*' || c == '^' || c == '|') {
                    if (segment.length() > longest.length())
                        longest = segment.toString();
                    segment.setLength(0);
                } else
                    segment.append(c);
            }
            return longest.length() < 4 ? null : longest.substring(0, 4).toLowerCase(Locale.ROOT);
        }

        boolean matches(String url) {
            Pattern compiled = regex;
            if (compiled == null) {
                StringBuilder regexText = new StringBuilder();
                if (host != null)
                    regexText.append('^');
                else if (pattern.startsWith("||"))
                    regexText.append("^https?://(?:[^/?#]*\\.)?");

                int start = (host == null && pattern.startsWith("||") ? 2 : 0);
                if (start == 0 && pattern.startsWith("|")) {
                    regexText.append('^');
                    start = 1;
                }

                StringBuilder literal = new StringBuilder();
                for (int i = start; i < pattern.length(); i++) {
                    char c = pattern.charAt(i);
                    if (c == '*' || c == '^' || (c == '|' && i == pattern.length() - 1)) {
                        if (literal.length() > 0) {
                            regexText.append(Pattern.quote(literal.toString()));
                            literal.setLength(0);
                        }
                        if (c == '*')
                            regexText.append(".*");
                        else if (c == '^')
                            regexText.append("(?:[^A-Za-z0-9_.%-]|$)");
                        else
                            regexText.append('$');
                    } else
                        literal.append(c);
                }
                if (literal.length() > 0)
                    regexText.append(Pattern.quote(literal.toString()));
                compiled = Pattern.compile(regexText.toString(),
                        matchCase ? 0 : Pattern.CASE_INSENSITIVE);
                regex = compiled;
            }
            return compiled.matcher(url).find();
        }
    }
}
