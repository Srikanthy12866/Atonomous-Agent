package com.srikanth.aiagent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Disposable multi-repository sandbox. Clones every configured repository with the configured GitHub
 * credentials (passed through the process environment, never written to .git/config or logs), applies
 * validated model edits, commits them on a ticket-named branch, pushes the branch and cleans up.
 */
@Service
public class RepoSandboxService {

    private static final Logger log = LoggerFactory.getLogger(RepoSandboxService.class);

    public record RepoWorkspace(String repository, Path dir, String defaultBranch, String baseSha) {}

    public record SandboxSession(Long runId, Path root, Map<String, RepoWorkspace> repos, List<String> failures) {}

    /** One model-proposed edit. operation is REPLACE (find/replace) or CREATE (content). */
    public record FileEdit(String repository, String path, String operation, String find, String replace, String content) {}

    public record ApplyResult(List<String> changedFiles, Set<String> changedRepositories, List<String> errors) {}

    public record FileContext(String repository, String path, String content, boolean excerpted) {}

    private static final int MAX_EDITS = 40;
    private static final int MAX_FILE_BYTES = 600_000;
    private static final int MAX_CREATE_CHARS = 200_000;
    private static final int MAX_DIFF_CHARS = 60_000;
    private static final Set<String> SOURCE_EXTENSIONS = Set.of(
            ".java", ".js", ".jsx", ".ts", ".tsx", ".mjs", ".cjs", ".css", ".scss", ".html", ".sql", ".md", ".json", ".xml");

    private final CommandRunner commandRunner;
    private final PatchProposalService patchProposalService;
    private final String githubToken;
    private final String githubOwner;
    private final String cloneBaseUrl;
    private final List<String> repositories;
    private final String sandboxDir;
    private final long gitTimeoutMs;

    public RepoSandboxService(
            CommandRunner commandRunner,
            PatchProposalService patchProposalService,
            @Value("${app.git.github-token:}") String githubToken,
            @Value("${app.git.github-owner:Srikanthy12866}") String githubOwner,
            @Value("${app.git.clone-base-url:https://github.com}") String cloneBaseUrl,
            @Value("${app.agent.repos:srikanthy,go-seek-backend,Atonomous-Agent,auth-service,email-service,Go-Seek}") String repos,
            @Value("${app.agent.sandbox-dir:}") String sandboxDir,
            @Value("${app.agent.git-timeout-ms:180000}") long gitTimeoutMs) {
        this.commandRunner = commandRunner;
        this.patchProposalService = patchProposalService;
        this.githubToken = githubToken == null ? "" : githubToken.trim();
        this.githubOwner = githubOwner == null ? "" : githubOwner.trim();
        this.cloneBaseUrl = cloneBaseUrl == null ? "https://github.com" : cloneBaseUrl.trim().replaceAll("/+$", "");
        this.repositories = Arrays.stream((repos == null ? "" : repos).split(","))
                .map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
        this.sandboxDir = sandboxDir == null ? "" : sandboxDir.trim();
        this.gitTimeoutMs = gitTimeoutMs;
    }

    public List<String> configuredRepositories() {
        return repositories;
    }

    // ------------------------------------------------------------------ clone

    public SandboxSession cloneAll(Long runId, Consumer<String> progress) {
        return cloneRepositories(runId, repositories, progress);
    }

    /**
     * Clones only the specified allowlisted repository(s) assigned to the ticket.
     */
    public SandboxSession cloneRepositories(Long runId, List<String> requestedRepos, Consumer<String> progress) {
        List<String> reposToClone = new ArrayList<>();
        if (requestedRepos != null) {
            for (String req : requestedRepos) {
                if (req == null || req.isBlank()) continue;
                for (String configured : repositories) {
                    if (configured.equalsIgnoreCase(req.trim()) && !reposToClone.contains(configured)) {
                        reposToClone.add(configured);
                    }
                }
            }
        }
        if (reposToClone.isEmpty() && !repositories.isEmpty()) {
            reposToClone.add(repositories.get(0));
        }

        Path root;
        try {
            Path base = sandboxDir.isBlank() ? null : Path.of(sandboxDir);
            if (base != null) {
                Files.createDirectories(base);
                root = Files.createTempDirectory(base, "ai-run-" + runId + "-");
            } else {
                root = Files.createTempDirectory("ai-run-" + runId + "-");
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot create sandbox directory: " + ex.getMessage(), ex);
        }

        Map<String, RepoWorkspace> cloned = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (String repo : reposToClone) {
            Path dir = root.resolve(repo);
            String url = cloneBaseUrl + "/" + githubOwner + "/" + repo + ".git";
            progress.accept("Cloning " + githubOwner + "/" + repo + " ...");
            CommandRunner.Result res = commandRunner.run(root,
                    List.of("git", "clone", "--depth", "1", "--branch", "main", "--single-branch", "--no-tags", "--quiet", url, dir.toString()),
                    gitTimeoutMs, authEnv());
            if (!res.ok() && !res.timedOut()) {
                deleteDirectoryQuietly(dir);
                res = commandRunner.run(root,
                        List.of("git", "clone", "--depth", "1", "--no-tags", "--quiet", url, dir.toString()),
                        gitTimeoutMs, authEnv());
            }
            if (!res.ok()) {
                String reason = res.timedOut() ? "timed out" : redact(firstLine(res.stderr()));
                failures.add(repo + ": " + reason);
                progress.accept("Could not clone " + repo + " (" + reason + ")");
                continue;
            }
            String branch = gitOut(dir, "rev-parse", "--abbrev-ref", "HEAD");
            String sha = gitOut(dir, "rev-parse", "HEAD");
            cloned.put(repo, new RepoWorkspace(repo, dir, branch, sha));
            progress.accept("Cloned " + repo + " @ " + branch + " (" + shortSha(sha) + ")");
        }
        return new SandboxSession(runId, root, cloned, failures);
    }

    public void cleanup(SandboxSession session) {
        if (session == null || session.root() == null || !Files.exists(session.root())) {
            return;
        }
        deleteDirectoryQuietly(session.root());
    }

    private void deleteDirectoryQuietly(Path target) {
        if (target == null || !Files.exists(target)) {
            return;
        }
        try (var walk = Files.walk(target)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ex) {
            log.warn("Sandbox directory cleanup incomplete for {}: {}", target, ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ reading

    public List<String> listSourceFiles(RepoWorkspace ws) {
        CommandRunner.Result res = commandRunner.run(ws.dir(), List.of("git", "ls-files"), 30_000, Map.of());
        if (!res.ok()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String line : res.stdout().split("\\R")) {
            String p = line.trim();
            if (p.isEmpty() || p.contains("node_modules/") || p.endsWith("package-lock.json")) continue;
            boolean editableRoot = p.startsWith("src/") || p.startsWith("tests/") || p.startsWith("test/") || p.startsWith("docs/");
            boolean rootContext = !p.contains("/") && (p.equals("package.json") || p.equals("pom.xml") || p.equalsIgnoreCase("README.md"));
            if (!(editableRoot || rootContext)) continue;
            String lower = p.toLowerCase(Locale.ROOT);
            if (SOURCE_EXTENSIONS.stream().noneMatch(lower::endsWith)) continue;
            out.add(p);
            if (out.size() >= 700) break;
        }
        return out;
    }

    public boolean fileExists(RepoWorkspace ws, String relativePath) {
        Path p = resolveInside(ws, relativePath);
        return p != null && Files.isRegularFile(p);
    }

    /** Reads a file (or keyword excerpts if it is larger than maxChars). Returns null when unreadable. */
    public FileContext readFile(RepoWorkspace ws, String relativePath, int maxChars, List<String> keywords) {
        try {
            patchProposalService.validateReadPath(relativePath);
        } catch (SecurityException ex) {
            return null;
        }
        Path p = resolveInside(ws, relativePath);
        if (p == null || !Files.isRegularFile(p)) return null;
        try {
            if (Files.size(p) > MAX_FILE_BYTES) return null;
            String content = Files.readString(p, StandardCharsets.UTF_8);
            if (content.length() <= maxChars) {
                return new FileContext(ws.repository(), relativePath, content, false);
            }
            return new FileContext(ws.repository(), relativePath, excerpt(content, keywords, maxChars), true);
        } catch (IOException ex) {
            return null;
        }
    }

    static String excerpt(String content, List<String> keywords, int maxChars) {
        if (content.length() <= maxChars) {
            return content;
        }
        String[] lines = content.split("\n", -1);
        List<String> kws = keywords == null ? List.of() : keywords.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(k -> k.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();

        // Compute inverse line-frequency weights so specific identifiers (e.g. 'busyContactId', 'reject')
        // outweigh ubiquitous words (e.g. 'admin', 'const', 'button') across 3000+ line files.
        double[] kwWeights = new double[kws.size()];
        for (int k = 0; k < kws.size(); k++) {
            String term = kws.get(k);
            int df = 0;
            for (String line : lines) {
                if (line.toLowerCase(Locale.ROOT).contains(term)) {
                    df++;
                }
            }
            kwWeights[k] = df == 0 ? 0.0 : (1.0 / Math.log(2.0 + df));
        }

        double[] lineScores = new double[lines.length];
        for (int i = 0; i < lines.length; i++) {
            String lower = lines[i].toLowerCase(Locale.ROOT);
            double s = 0.0;
            for (int k = 0; k < kws.size(); k++) {
                if (kwWeights[k] > 0.0 && lower.contains(kws.get(k))) {
                    s += kwWeights[k];
                }
            }
            lineScores[i] = s;
        }

        int windowSize = 70;
        int step = 35;
        List<int[]> windows = new ArrayList<>();
        List<Double> windowScores = new ArrayList<>();
        for (int start = 0; start < lines.length; start += step) {
            int end = Math.min(lines.length, start + windowSize);
            double ws = 0.0;
            for (int i = start; i < end; i++) {
                ws += lineScores[i];
            }
            if (ws > 0.0) {
                windows.add(new int[]{start, end});
                windowScores.add(ws);
            }
            if (end == lines.length) break;
        }

        boolean[] keep = new boolean[lines.length];
        int charBudget = Math.max(1_000, maxChars - 600);
        int usedChars = 0;

        // Always keep top header/state declarations (~70 lines) when budget allows
        int headerLines = Math.min(lines.length, 70);
        for (int i = 0; i < headerLines; i++) {
            int len = lines[i].length() + 1;
            if (usedChars + len > charBudget / 3) break;
            keep[i] = true;
            usedChars += len;
        }

        // Rank windows by specificity score descending and greedily add lines within budget
        List<Integer> order = new ArrayList<>();
        for (int idx = 0; idx < windows.size(); idx++) order.add(idx);
        order.sort((a, b) -> Double.compare(windowScores.get(b), windowScores.get(a)));

        for (int idx : order) {
            int[] w = windows.get(idx);
            int added = 0;
            for (int i = w[0]; i < w[1]; i++) {
                if (!keep[i]) added += lines[i].length() + 1;
            }
            if (usedChars + added > charBudget) {
                // Add partial high-scoring lines if almost full, otherwise try smaller window
                for (int i = w[0]; i < w[1] && usedChars < charBudget; i++) {
                    if (!keep[i] && usedChars + lines[i].length() + 1 <= charBudget) {
                        keep[i] = true;
                        usedChars += lines[i].length() + 1;
                    }
                }
                continue;
            }
            for (int i = w[0]; i < w[1]; i++) keep[i] = true;
            usedChars += added;
            if (usedChars >= charBudget) break;
        }

        StringBuilder sb = new StringBuilder();
        boolean any = false;
        int i = 0;
        while (i < lines.length && sb.length() < maxChars) {
            if (!keep[i]) {
                i++;
                continue;
            }
            int start = i;
            StringBuilder block = new StringBuilder();
            while (i < lines.length && keep[i]) {
                String lineWithNl = lines[i] + "\n";
                if (sb.length() + block.length() + lineWithNl.length() + 64 > maxChars) {
                    break;
                }
                block.append(lineWithNl);
                i++;
            }
            if (block.isEmpty()) break;
            sb.append("/* ---- excerpt: lines ").append(start + 1).append('-').append(i)
                    .append(" of ").append(lines.length).append(" ---- */\n");
            sb.append(block);
            any = true;
            // Skip remaining kept lines in this block if we hit maxChars
            while (i < lines.length && keep[i] && sb.length() + 80 >= maxChars) {
                i++;
            }
        }
        if (!any) {
            return content.substring(0, Math.min(maxChars, content.length()));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ editing

    public ApplyResult applyEdits(SandboxSession session, List<FileEdit> edits) {
        List<String> errors = new ArrayList<>();
        if (edits == null || edits.isEmpty()) {
            return new ApplyResult(List.of(), Set.of(), errors);
        }
        if (edits.size() > MAX_EDITS) {
            errors.add("Too many edits in one response (" + edits.size() + " > " + MAX_EDITS + ")");
            return new ApplyResult(List.of(), Set.of(), errors);
        }

        Map<Path, String> pending = new LinkedHashMap<>();
        Map<Path, String> labels = new LinkedHashMap<>();
        Set<String> repos = new LinkedHashSet<>();

        for (FileEdit edit : edits) {
            String label = (edit == null ? "?" : edit.repository() + "/" + edit.path());
            try {
                if (edit == null) throw new IllegalArgumentException("empty edit");
                RepoWorkspace ws = session.repos().get(edit.repository());
                if (ws == null) {
                    throw new IllegalArgumentException("repository '" + edit.repository() + "' is not in the sandbox (available: "
                            + String.join(", ", session.repos().keySet()) + ")");
                }
                patchProposalService.validateEditPath(edit.repository(), edit.path());
                Path file = resolveInside(ws, edit.path());
                if (file == null) throw new IllegalArgumentException("path escapes repository");

                String op = edit.operation() == null ? "" : edit.operation().trim().toUpperCase(Locale.ROOT);
                if (op.equals("CREATE")) {
                    if (Files.exists(file) || pending.containsKey(file)) {
                        throw new IllegalArgumentException("file already exists - use REPLACE to modify it");
                    }
                    String content = edit.content() == null ? "" : edit.content();
                    if (content.isBlank() || content.length() > MAX_CREATE_CHARS) {
                        throw new IllegalArgumentException("CREATE content is empty or larger than " + MAX_CREATE_CHARS + " characters");
                    }
                    pending.put(file, content.replace("\r\n", "\n"));
                } else if (op.equals("REPLACE")) {
                    if (!Files.isRegularFile(file) && !pending.containsKey(file)) {
                        throw new IllegalArgumentException("file does not exist");
                    }
                    String current = pending.containsKey(file) ? pending.get(file) : Files.readString(file, StandardCharsets.UTF_8);
                    pending.put(file, replaceUnique(current, edit.find(), edit.replace()));
                } else {
                    throw new IllegalArgumentException("unsupported operation '" + edit.operation() + "' (use REPLACE or CREATE)");
                }
                labels.put(file, edit.path());
                repos.add(edit.repository());
            } catch (SecurityException | IllegalArgumentException | IOException ex) {
                errors.add(label + ": " + ex.getMessage());
            }
        }

        if (!errors.isEmpty()) {
            return new ApplyResult(List.of(), Set.of(), errors);
        }
        List<String> changed = new ArrayList<>();
        for (var entry : pending.entrySet()) {
            try {
                Files.createDirectories(entry.getKey().getParent());
                Files.writeString(entry.getKey(), entry.getValue(), StandardCharsets.UTF_8);
                changed.add(labels.get(entry.getKey()));
            } catch (IOException ex) {
                errors.add(labels.get(entry.getKey()) + ": cannot write file (" + ex.getMessage() + ")");
            }
        }
        return new ApplyResult(changed, repos, errors);
    }

    static String replaceUnique(String current, String find, String replace) {
        if (find == null || find.isBlank()) {
            throw new IllegalArgumentException("REPLACE requires a non-empty 'find' text");
        }
        boolean crlf = current.contains("\r\n");
        String f = crlf ? toCrlf(find) : find.replace("\r\n", "\n");
        String r = replace == null ? "" : (crlf ? toCrlf(replace) : replace.replace("\r\n", "\n"));
        int idx = current.indexOf(f);
        if (idx < 0) {
            String first = find.strip().lines().findFirst().orElse("");
            throw new IllegalArgumentException("'find' text was not found verbatim in the file (starts with: \""
                    + (first.length() > 80 ? first.substring(0, 80) : first) + "\")");
        }
        if (current.indexOf(f, idx + 1) >= 0) {
            throw new IllegalArgumentException("'find' text matches more than once - include more surrounding lines to make it unique");
        }
        if (f.equals(r)) {
            throw new IllegalArgumentException("'find' and 'replace' are identical (no-op edit)");
        }
        return current.substring(0, idx) + r + current.substring(idx + f.length());
    }

    private static String toCrlf(String s) {
        return s.replace("\r\n", "\n").replace("\n", "\r\n");
    }

    // ------------------------------------------------------------------ git

    /** Creates (or continues) the ticket branch and commits all changes. Returns the new HEAD sha, or null if nothing changed. */
    public String commitOnBranch(RepoWorkspace ws, String branch, String message) {
        String current = gitOut(ws.dir(), "rev-parse", "--abbrev-ref", "HEAD");
        if (!branch.equals(current)) {
            gitOrThrow(ws.dir(), "checkout", "-b", branch);
        }
        gitOrThrow(ws.dir(), "add", "-A");
        CommandRunner.Result staged = git(ws.dir(), "diff", "--cached", "--quiet");
        if (staged.exitCode() == 0) {
            return null;
        }
        gitOrThrow(ws.dir(), "-c", "user.name=AI Ticket Agent", "-c", "user.email=ai-agent@users.noreply.github.com",
                "commit", "--quiet", "-m", message);
        return gitOut(ws.dir(), "rev-parse", "HEAD");
    }

    public void push(RepoWorkspace ws, String branch) {
        IllegalStateException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            CommandRunner.Result res = commandRunner.run(ws.dir(),
                    List.of("git", "push", "--quiet", "origin", branch), gitTimeoutMs, authEnv());
            if (res.ok()) return;
            last = new IllegalStateException("git push failed for " + ws.repository() + ": "
                    + (res.timedOut() ? "timed out" : redact(firstLine(res.stderr()))));
        }
        throw last;
    }

    public String diffAgainstBase(RepoWorkspace ws) {
        CommandRunner.Result res = git(ws.dir(), "diff", "--no-color", ws.baseSha(), "HEAD");
        String diff = res.stdout();
        if (diff.length() > MAX_DIFF_CHARS) {
            return diff.substring(0, MAX_DIFF_CHARS) + "\n...[diff truncated for storage]";
        }
        return diff;
    }

    public List<String> changedFiles(RepoWorkspace ws) {
        CommandRunner.Result res = git(ws.dir(), "diff", "--name-only", ws.baseSha(), "HEAD");
        List<String> out = new ArrayList<>();
        for (String line : res.stdout().split("\\R")) {
            if (!line.isBlank()) out.add(line.trim());
        }
        return out;
    }

    public String headSha(RepoWorkspace ws) {
        return gitOut(ws.dir(), "rev-parse", "HEAD");
    }

    /** Verifies staged/committed diff has zero conflict markers or git structural errors. */
    public CommandRunner.Result verifyDiffIntegrity(RepoWorkspace ws) {
        return git(ws.dir(), "diff", "--check", ws.baseSha(), "HEAD");
    }

    // ------------------------------------------------------------------ branch naming

    /** ai/&lt;TICKET-CODE&gt;-&lt;title-slug&gt;-r&lt;runId&gt; - always under ai/, never main/master. */
    public static String buildBranchName(String ticketCode, String title, Long runId) {
        String code = ticketCode == null ? "" : ticketCode.replaceAll("[^A-Za-z0-9-]", "");
        if (code.isBlank()) code = "ticket";
        String slug = title == null ? "" : title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > 40) slug = slug.substring(0, 40).replaceAll("-+$", "");
        return "ai/" + code + (slug.isEmpty() ? "" : "-" + slug) + "-r" + runId;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, String> authEnv() {
        if (githubToken.isBlank()) return Map.of();
        String basic = Base64.getEncoder().encodeToString(("x-access-token:" + githubToken).getBytes(StandardCharsets.UTF_8));
        return Map.of(
                "GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http.extraheader",
                "GIT_CONFIG_VALUE_0", "Authorization: Basic " + basic);
    }

    private CommandRunner.Result git(Path dir, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(Arrays.asList(args));
        return commandRunner.run(dir, cmd, 60_000, Map.of());
    }

    private void gitOrThrow(Path dir, String... args) {
        CommandRunner.Result res = git(dir, args);
        if (!res.ok()) {
            throw new IllegalStateException("git " + args[0] + " failed: " + redact(firstLine(res.stderr().isBlank() ? res.stdout() : res.stderr())));
        }
    }

    private String gitOut(Path dir, String... args) {
        CommandRunner.Result res = git(dir, args);
        return res.ok() ? res.stdout().trim() : "";
    }

    private Path resolveInside(RepoWorkspace ws, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return null;
        Path root = ws.dir().toAbsolutePath().normalize();
        Path p = root.resolve(relativePath.trim().replace('\\', '/')).normalize();
        return p.startsWith(root) ? p : null;
    }

    private String redact(String text) {
        if (text == null) return "";
        String out = text;
        if (!githubToken.isBlank()) {
            out = out.replace(githubToken, "***");
            out = out.replace(Base64.getEncoder().encodeToString(("x-access-token:" + githubToken).getBytes(StandardCharsets.UTF_8)), "***");
        }
        return out;
    }

    private static String firstLine(String text) {
        if (text == null) return "";
        return text.strip().lines().findFirst().orElse("");
    }

    private static String shortSha(String sha) {
        return sha == null || sha.length() < 8 ? String.valueOf(sha) : sha.substring(0, 8);
    }
}
