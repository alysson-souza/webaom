/*
 * WebAOM - Web Anime-O-Matic
 * Copyright (C) 2005-2010 epoximator 2025 Alysson Souza
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License version 2 as published by the Free
 * Software Foundation.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program; if not, see <https://www.gnu.org/licenses/>.
 */

package epox.webaom.cli;

import static epox.webaom.cli.CliText.firstNonBlank;
import static epox.webaom.cli.CliText.usefulMessage;
import static epox.webaom.cli.CliText.valueOr;

import epox.util.UserPass;
import epox.webaom.AppContext;
import epox.webaom.Job;
import epox.webaom.Options;
import epox.webaom.cli.CliApplication.MylistAction;
import epox.webaom.cli.CliApplication.MylistOverrides;
import epox.webaom.cli.CliOutput.Format;
import epox.webaom.cli.CliStyle.Mode;
import epox.webaom.util.PlatformPaths;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

/** Picocli command tree for the headless WebAOM interface. */
@Command(
        name = "webaom",
        description = "Identify anime files by content against AniDB, then rename, move, and track them.",
        mixinStandardHelpOptions = true,
        versionProvider = Cli.VersionProvider.class,
        subcommands = {
            Cli.ProcessCommand.class,
            Cli.IdentifyCommand.class,
            Cli.RenameCommand.class,
            Cli.HashCommand.class,
            Cli.MylistCommand.class,
            Cli.JobsCommand.class,
            Cli.RulesCommand.class,
            Cli.ConfigCommand.class,
            Cli.LoginCommand.class,
            Cli.LogoutCommand.class,
            Cli.DoctorCommand.class,
            Cli.DbCommand.class
        })
public final class Cli implements Callable<Integer> {
    @Spec
    private CommandSpec spec;

    @Option(
            names = "--config",
            paramLabel = "FILE",
            description = "Read and save settings in FILE instead of the default configuration.",
            scope = ScopeType.INHERIT)
    private Path configPath;

    @Option(
            names = {"-q", "--quiet"},
            description = "Print results only, without per-file progress.",
            scope = ScopeType.INHERIT)
    private boolean quiet;

    @Option(
            names = {"-v", "--verbose"},
            description = "Print additional detail for each file.",
            scope = ScopeType.INHERIT)
    private boolean verbose;

    @Option(
            names = "--color",
            paramLabel = "WHEN",
            description = "Color output: ${COMPLETION-CANDIDATES} (default: ${DEFAULT-VALUE}).",
            defaultValue = "auto",
            scope = ScopeType.INHERIT)
    private Mode colorMode = Mode.AUTO;

    @Option(
            names = "--hyperlinks",
            paramLabel = "WHEN",
            description = "Make printed paths and AniDB links clickable: "
                    + "${COMPLETION-CANDIDATES} (default: ${DEFAULT-VALUE}).",
            defaultValue = "auto",
            scope = ScopeType.INHERIT)
    private Mode hyperlinkMode = Mode.AUTO;

    @Option(names = "--no-color", description = "Disable colored output.", scope = ScopeType.INHERIT)
    private boolean noColor;

    private boolean interactive;
    private BooleanSupplier stderrTerminal = () -> false;
    private CliCancellation.SignalHandling signalHandling = CliCancellation.NO_SIGNALS;
    private CliPrompt.Factory promptFactory = CliPrompt.SYSTEM;
    private InputStream standardInput = System.in;
    private CliApplication.ConnectionFactory connections;
    private Path sessionLock;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getOut());
        return 0;
    }

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    public static int execute(String... args) {
        return execute(
                standardOutput(System.out),
                new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true),
                terminalInteractive(),
                CliPrompt.SYSTEM,
                System.in,
                CliTerminal::stderrIsTerminal,
                CliCancellation.INTERRUPT_SIGNAL,
                args);
    }

    static int execute(PrintWriter out, PrintWriter err, String... args) {
        return execute(out, err, false, CliPrompt.SYSTEM, args);
    }

    static int execute(PrintWriter out, PrintWriter err, boolean interactive, String... args) {
        return execute(out, err, interactive, CliPrompt.SYSTEM, args);
    }

    /**
     * The writer for results on {@code stream}, the process's standard output. A {@link PrintStream} such as
     * {@code System.out} records a failed write instead of passing it on, so the writer's own error flag would never
     * see a full disk or a closed pipe; its {@link PrintWriter#checkError} asks the stream as well.
     */
    static PrintWriter standardOutput(PrintStream stream) {
        return new PrintWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8), true) {
            @Override
            public boolean checkError() {
                return super.checkError() || stream.checkError();
            }
        };
    }

    static int execute(PrintWriter out, PrintWriter err, InputStream standardInput, String... args) {
        return execute(out, err, false, CliPrompt.SYSTEM, standardInput, () -> false, CliCancellation.NO_SIGNALS, args);
    }

    /** Runs as if stdin and stdout were a terminal when {@code interactive}, and stderr when {@code stderrTerminal}. */
    static int execute(
            PrintWriter out,
            PrintWriter err,
            boolean interactive,
            boolean stderrTerminal,
            CliPrompt.Factory promptFactory,
            String... args) {
        return execute(
                out,
                err,
                interactive,
                promptFactory,
                System.in,
                () -> stderrTerminal,
                CliCancellation.NO_SIGNALS,
                args);
    }

    static int execute(
            PrintWriter out, PrintWriter err, boolean interactive, CliPrompt.Factory promptFactory, String... args) {
        return execute(out, err, interactive, promptFactory, System.in, () -> false, CliCancellation.NO_SIGNALS, args);
    }

    /**
     * Runs as {@link #execute(PrintWriter, PrintWriter, boolean, CliPrompt.Factory, String...)} does, reaching AniDB
     * through {@code connections} and holding the AniDB lock at {@code sessionLock}.
     */
    static int execute(
            PrintWriter out,
            PrintWriter err,
            boolean interactive,
            CliPrompt.Factory promptFactory,
            InputStream standardInput,
            CliApplication.ConnectionFactory connections,
            Path sessionLock,
            String... args) {
        Cli root = newRoot(interactive, promptFactory, standardInput, () -> false, CliCancellation.NO_SIGNALS);
        root.connections = connections;
        root.sessionLock = sessionLock;
        return run(root, out, err, args);
    }

    private static int execute(
            PrintWriter out,
            PrintWriter err,
            boolean interactive,
            CliPrompt.Factory promptFactory,
            InputStream standardInput,
            BooleanSupplier stderrTerminal,
            CliCancellation.SignalHandling signalHandling,
            String... args) {
        return run(newRoot(interactive, promptFactory, standardInput, stderrTerminal, signalHandling), out, err, args);
    }

    private static Cli newRoot(
            boolean interactive,
            CliPrompt.Factory promptFactory,
            InputStream standardInput,
            BooleanSupplier stderrTerminal,
            CliCancellation.SignalHandling signalHandling) {
        Cli root = new Cli();
        root.interactive = interactive;
        root.stderrTerminal = stderrTerminal;
        root.signalHandling = signalHandling;
        root.promptFactory = promptFactory;
        root.standardInput = standardInput;
        return root;
    }

    private static int run(Cli root, PrintWriter out, PrintWriter err, String... args) {
        boolean interactive = root.interactive;
        CommandLine commandLine = new CommandLine(root);
        // Usage lines and hints name the command the user actually ran (JAR, AppImage, native launcher).
        commandLine.setCommandName(LaunchedCommand.current());
        commandLine.setOut(out);
        commandLine.setErr(err);
        commandLine.setCaseInsensitiveEnumValuesAllowed(true);
        CliStyle handlerStyle = styleFromArguments(interactive, args);
        CommandLine.Help.Ansi helpAnsi =
                handlerStyle.colorsEnabled() ? CommandLine.Help.Ansi.ON : CommandLine.Help.Ansi.OFF;
        commandLine.setColorScheme(CommandLine.Help.defaultColorScheme(helpAnsi));
        commandLine.setExecutionExceptionHandler((exception, cmd, parseResult) -> {
            Throwable cause = exception;
            while (true) {
                if (cause instanceof CliException cliException) {
                    String message = handlerStyle.messageWithPath(cliException.getMessage(), cliException.linkedPath());
                    if (cliException.isError()) {
                        cmd.getErr().println(handlerStyle.error("Error:") + " " + message);
                    } else {
                        cmd.getErr().println(message);
                    }
                    return cliException.exitCode();
                }
                if (cause.getCause() == null || cause == cause.getCause()) {
                    break;
                }
                cause = cause.getCause();
            }
            cmd.getErr().println(handlerStyle.error("Error:") + " " + handlerStyle.text(usefulMessage(cause)));
            return CliExitCode.FAILED;
        });
        commandLine.setParameterExceptionHandler((exception, arguments) -> {
            exception
                    .getCommandLine()
                    .getErr()
                    .println(handlerStyle.error("Error:") + " " + handlerStyle.text(exception.getMessage()));
            exception
                    .getCommandLine()
                    .getErr()
                    .println(handlerStyle.detail("Try '"
                            + exception.getCommandLine().getCommandSpec().qualifiedName()
                            + " --help' for more information."));
            return CliExitCode.USAGE;
        });
        int exitCode = commandLine.execute(args);
        // PrintWriter records write errors instead of throwing them, so a report lost to a full disk or a
        // closed pipe would otherwise still exit 0.
        out.flush();
        if (out.checkError()) {
            err.println(handlerStyle.error("Error:") + " Could not write results to standard output. Changes this "
                    + "command already applied did take effect.");
            err.flush();
            // A stop code (3, 4, 5, 130) already says more than "the report was lost".
            return exitCode == CliExitCode.OK || exitCode == CliExitCode.FAILED ? CliExitCode.NEEDS_USER : exitCode;
        }
        return exitCode;
    }

    private static CliStyle styleFromArguments(boolean interactive, String... args) {
        Mode color = Mode.AUTO;
        Mode hyperlinks = Mode.AUTO;
        boolean noColor = false;
        for (int index = 0; index < args.length; index++) {
            String argument = args[index];
            if ("--".equals(argument)) {
                break;
            } else if ("--no-color".equals(argument)) {
                noColor = true;
            } else if (argument.startsWith("--color=")) {
                color = Mode.parse(argument.substring("--color=".length()));
            } else if ("--color".equals(argument) && index + 1 < args.length) {
                color = Mode.parse(args[++index]);
            } else if (argument.startsWith("--hyperlinks=")) {
                hyperlinks = Mode.parse(argument.substring("--hyperlinks=".length()));
            } else if ("--hyperlinks".equals(argument) && index + 1 < args.length) {
                hyperlinks = Mode.parse(args[++index]);
            }
        }
        String noColorEnvironment = System.getenv("NO_COLOR");
        boolean noColorPresent = noColorEnvironment != null && !noColorEnvironment.isEmpty();
        return CliStyle.resolve(noColor ? Mode.NEVER : color, hyperlinks, interactive, noColorPresent);
    }

    private static boolean terminalInteractive() {
        String terminal = System.getenv("TERM");
        return System.console() != null && (terminal == null || !"dumb".equalsIgnoreCase(terminal));
    }

    private CliStyle style() {
        String noColorEnvironment = System.getenv("NO_COLOR");
        boolean noColorPresent = noColorEnvironment != null && !noColorEnvironment.isEmpty();
        return CliStyle.resolve(noColor ? Mode.NEVER : colorMode, hyperlinkMode, interactive, noColorPresent);
    }

    private CliOutput output(CommandSpec commandSpec) {
        Format format =
                commandSpec.userObject() instanceof PrintsData command ? command.formatOption().format : Format.TABLE;
        PrintWriter err = commandSpec.commandLine().getErr();
        // Only file commands report progress, so only they ask what stderr is attached to.
        CliProgress progress = quiet || !(commandSpec.userObject() instanceof FileCommand)
                ? CliProgress.disabled(err)
                : new CliProgress(
                        err, stderrTerminal.getAsBoolean(), CliTerminal::stderrWidth, System::currentTimeMillis);
        return new CliOutput(commandSpec.commandLine().getOut(), err, format, quiet, verbose, style(), progress);
    }

    private CliApplication open(boolean database) throws CliException {
        CliApplication application = CliApplication.open(configPath, database, connections);
        if (sessionLock != null) {
            application.setSessionLockPath(sessionLock);
        }
        return application;
    }

    /** Opens for a command that only reads the database, leaving it as it is and creating none. */
    private CliApplication openForReading() throws CliException {
        return openStored(true);
    }

    /** Opens for a command that changes only what is stored, without creating a database that doesn't exist yet. */
    private CliApplication openExisting() throws CliException {
        return openStored(false);
    }

    private CliApplication openStored(boolean readOnly) throws CliException {
        CliApplication application = open(false);
        try {
            if (readOnly) {
                application.openDatabaseForReading();
            } else {
                application.openExistingDatabase();
            }
        } catch (CliException exception) {
            application.close();
            throw exception;
        }
        return application;
    }

    private CliInput openPrompt(String command) throws CliException {
        if (!interactive) {
            throw new CliException(command + " requires an interactive terminal.", CliExitCode.USAGE);
        }
        return promptFactory.open(style());
    }

    /**
     * Reads a named input whole: standard input for {@code -}, the file otherwise. A file that can't be read is a
     * usage error, like any other named path that doesn't exist.
     */
    private String readInput(String source) throws CliException {
        if (!"-".equals(source)) {
            try {
                return readFile(Path.of(source));
            } catch (java.nio.file.InvalidPathException exception) {
                throw new CliException(
                        "Can't read " + source + ": " + usefulMessage(exception), CliExitCode.USAGE, exception);
            }
        }
        try {
            return new String(standardInput.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new CliException(
                    "Can't read standard input: " + usefulMessage(exception), CliExitCode.USAGE, exception);
        }
    }

    /** Reads a named file whole. A file that can't be read is a usage error. */
    private static String readFile(Path file) throws CliException {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new CliException(
                    "Can't read " + file + ": " + usefulMessage(exception), CliExitCode.USAGE, exception);
        }
    }

    /**
     * Whether a command may stop to ask before applying: stdin, stdout and stderr are all a terminal and the
     * results are a table. With stderr redirected the question would go to the log and the user would see only a
     * silent wait; with JSON the output is for a program.
     */
    private boolean canAsk(CliOutput output) {
        return interactive && stderrTerminal.getAsBoolean() && output.isTable();
    }

    /**
     * Asks a yes/no question on stderr; only y or yes approves. Enter and end of input decline. Ctrl-C cancels,
     * read by the prompt itself while it is open rather than by the run's own Ctrl-C handling.
     */
    private boolean confirm(String question, CliCancellation cancellation) throws CliException {
        try (CliCancellation.Handle lifted = cancellation.liftSignals();
                CliInput input = promptFactory.openOnStderr(style())) {
            String answer = input.readLine(question);
            String normalized = answer == null ? "" : answer.trim();
            return normalized.equalsIgnoreCase("y") || normalized.equalsIgnoreCase("yes");
        } catch (CliPrompt.Cancelled cancelled) {
            if (cancelled.exitCode() == CliExitCode.CANCELLED) {
                throw cancelled;
            }
            return false;
        } catch (CliException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new CliException("Could not read the answer: " + usefulMessage(exception), CliExitCode.FAILED);
        }
    }

    private String readConfirmation(String prompt) {
        if (!interactive) {
            return null;
        }
        try (CliInput input = openPrompt("Database upgrade")) {
            return input.readLine(prompt);
        } catch (CliPrompt.Cancelled cancelled) {
            throw cancelled;
        } catch (CliException | IOException exception) {
            return null;
        } catch (Exception exception) {
            return null;
        }
    }

    private static Cli root(CommandSpec spec) {
        return (Cli) spec.root().userObject();
    }

    private static int resultCode(List<CliFileResult> results) {
        return results.stream().anyMatch(CliFileResult::failed) ? CliExitCode.FAILED : CliExitCode.OK;
    }

    /** How many files, companions included, a rename preview would change when applied. */
    static long plannedChangeCount(List<CliFileResult> results) {
        return results.stream()
                .filter(CliApplication::canApplyMove)
                .mapToLong(result -> 1L + result.companionMoves.size())
                .sum();
    }

    /** A rerun after Ctrl-C must exclude explicit paths that the batch already moved. */
    private CliCancellation cancellation(CliApplication application) {
        CliCancellation cancellation = new CliCancellation(
                Thread.currentThread(),
                completed -> LaunchedCommand.recovery(spec.commandLine().getParseResult(), completed),
                signalHandling);
        application.setCancellation(cancellation);
        return cancellation;
    }

    /**
     * Runs a file command as {@link #runFiles(CliOutput, CliOutput.ResultView, FileRun)} does, with Ctrl-C handled
     * for its duration: the first one stops the batch and prints what it finished, a second one exits at once.
     */
    static List<CliFileResult> runFiles(
            CliOutput output, CliOutput.ResultView view, CliCancellation cancellation, FileRun run)
            throws CliException {
        cancellation.onFirstSignal(() -> output.notice("Stopping…"));
        cancellation.onSecondSignal(() -> exitNow(output));
        try (CliCancellation.Handle ignored = cancellation.handleSignals()) {
            List<CliFileResult> results = runFiles(output, view, run);
            // The final operation can finish despite the signal, in particular a move already in progress.
            if (cancellation.cancelled()) {
                throw CliException.cancelled(
                        "Stopped after the last result. Completed changes still apply.", CliExitCode.CANCELLED);
            }
            return results;
        } finally {
            // A Ctrl-C after the last file's work leaves its interrupt behind; the logout must not inherit it.
            cancellation.acknowledge();
        }
    }

    /**
     * Exits on a second Ctrl-C. Shutdown still tries to log out of AniDB, but only briefly; the session expires on
     * AniDB's side if the logout doesn't get through.
     */
    private static void exitNow(CliOutput output) {
        output.progress().close();
        Thread halt = new Thread(
                () -> {
                    try {
                        Thread.sleep(1_500);
                    } catch (InterruptedException ignored) {
                        // Halting now is what was asked for anyway.
                    }
                    Runtime.getRuntime().halt(CliExitCode.CANCELLED);
                },
                "webaom-cli-exit");
        halt.setDaemon(true);
        halt.start();
        System.exit(CliExitCode.CANCELLED);
    }

    /** A file command's work, which may stop early with the results it completed. */
    @FunctionalInterface
    interface FileRun {
        List<CliFileResult> run() throws CliException;
    }

    /**
     * Runs a file command whose results stream to stdout as each file finishes. When the run stops early, the
     * results it completed are still written, JSON as one valid array, before the reason goes to stderr.
     */
    static List<CliFileResult> runFiles(CliOutput output, CliOutput.ResultView view, FileRun run) throws CliException {
        output.beginResults(view);
        CliProgress progress = output.progress().startTicking();
        List<CliFileResult> results;
        try {
            results = run.run();
        } catch (CliException exception) {
            progress.close();
            List<CliFileResult> completed = exception.completedResults();
            if (completed != null) {
                output.finishStoppedResults(completed);
            }
            throw exception;
        } finally {
            progress.close();
        }
        output.finishResults(results);
        return results;
    }

    public static final class VersionProvider implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"WebAOM " + AppContext.VERSION};
        }
    }

    /** The {@code --format} option of every command that prints data. */
    static final class FormatOption {
        @Option(
                names = "--format",
                paramLabel = "FORMAT",
                description = "Result format: ${COMPLETION-CANDIDATES} (default: ${DEFAULT-VALUE}). TABLE is "
                        + "aligned for reading, JSON emits one array, JSONL one object per line.",
                defaultValue = "table")
        Format format = Format.TABLE;
    }

    /** A command whose stdout is data, in the format {@code --format} names. */
    private interface PrintsData {
        FormatOption formatOption();
    }

    private abstract static class FileCommand implements Callable<Integer>, PrintsData {
        @Spec
        protected CommandSpec spec;

        @Mixin
        private FormatOption formatOption;

        @Override
        public FormatOption formatOption() {
            return formatOption;
        }

        @Parameters(
                arity = "0..*",
                paramLabel = "PATH",
                description = "Files to process, or directories to scan recursively for the configured file types.")
        private List<Path> positionalPaths = List.of();

        @Option(
                names = "--files-from",
                paramLabel = "FILE",
                description = "Also process the paths listed in FILE, one per line; - reads standard input. An empty "
                        + "list is nothing to do.")
        private String filesFrom;

        @Option(
                names = {"-0", "--null"},
                description = "Paths in the --files-from list are separated by NUL characters, as `find -print0` "
                        + "and `fd -0` write them, instead of by lines.")
        private boolean nullSeparated;

        protected Cli root() {
            return Cli.root(spec);
        }

        /**
         * The paths to work on: the positional ones, then those listed by {@code --files-from}. Without a
         * {@code PATH} or a list there is nothing to name, which is a usage error; an empty list is not.
         */
        protected List<Path> paths(CliOutput output) throws CliException {
            if (nullSeparated && filesFrom == null) {
                throw new CommandLine.ParameterException(
                        spec.commandLine(), "-0/--null needs --files-from: it says how that list is separated.");
            }
            if (filesFrom == null) {
                if (positionalPaths.isEmpty()) {
                    throw new CommandLine.ParameterException(
                            spec.commandLine(), "Missing required parameter: 'PATH' (or --files-from FILE)");
                }
                return positionalPaths;
            }
            List<Path> paths = new ArrayList<>(positionalPaths);
            String source = "-".equals(filesFrom) ? "standard input" : filesFrom;
            for (String entry : root().readInput(filesFrom).split(nullSeparated ? "\0" : "\n")) {
                String name = !nullSeparated && entry.endsWith("\r") ? entry.substring(0, entry.length() - 1) : entry;
                if (name.isEmpty()) {
                    continue;
                }
                try {
                    paths.add(Path.of(name));
                } catch (java.nio.file.InvalidPathException exception) {
                    throw new CliException(
                            "Invalid path in " + source + ": " + usefulMessage(exception)
                                    + (nullSeparated ? "" : " (for NUL-separated input, add -0)"),
                            CliExitCode.USAGE,
                            exception);
                }
            }
            if (paths.isEmpty()) {
                // Nothing to do is not a failure (F22): the run reports no files and exits 0.
                output.notice("No files listed in " + source + ".");
            }
            return paths;
        }
    }

    @Command(
            name = "process",
            description = "Do what the desktop app's Start does: identify each file, add it to MyList, and rename "
                    + "and move it by the rules, each as the configuration says unless an option says otherwise. "
                    + "The plan is shown first. On a terminal you are asked before it is applied; anywhere else "
                    + "only --apply applies it.",
            mixinStandardHelpOptions = true)
    static final class ProcessCommand extends FileCommand {
        @Option(names = "--apply", description = "Apply the plan without asking.")
        private boolean apply;

        @Option(names = "--dry-run", description = "Show the plan and stop, without asking, even on a terminal.")
        private boolean dryRun;

        @Option(
                names = "--mylist",
                negatable = true,
                description = "Make sure each file is in MyList, or --no-mylist to leave MyList alone (default: "
                        + "the configuration's \"add to MyList\"). An entry you already have is kept as it is "
                        + "unless field options are given.")
        private Boolean mylist;

        @Option(
                names = "--rename",
                negatable = true,
                description = "Rename the files by the rules, or --no-rename to leave every file where it is "
                        + "(default: the configuration's \"auto rename\").")
        private Boolean rename;

        @Option(
                names = "--move",
                negatable = true,
                description = "Apply the move rules too, or --no-move to keep files in their folders (default: on "
                        + "whenever files are renamed, as Start does; rename needs --move for that).")
        private Boolean move;

        @Mixin
        private MylistFieldOptions fields;

        @Mixin
        private RulesFileOption rulesOption;

        @Mixin
        private RefreshOption refreshOption;

        @Mixin
        private FollowLinksOption followLinksOption;

        @Override
        public Integer call() throws Exception {
            rejectContradictions();
            Cli root = root();
            CliOutput output = root.output(spec);
            RuleDocument rules = rulesOption.read();
            List<Path> paths = paths(output);
            try (CliApplication application = root.open(true)) {
                Options options = application.options();
                CliApplication.Action mylistAction =
                        action(mylist, "mylist", options.getBoolean(Options.BOOL_ADD_FILE));
                CliApplication.Action renameAction =
                        action(rename, "rename", options.getBoolean(Options.BOOL_AUTO_RENAME));
                CliApplication.Action moveAction =
                        move == null ? new CliApplication.Action(renameAction.on(), null) : action(move, "move", false);
                rejectWhatTheConfigTurnsOff(mylistAction, renameAction);
                CliApplication.ProcessMode mode = apply
                        ? CliApplication.ProcessMode.APPLY
                        : !dryRun && root.canAsk(output)
                                ? CliApplication.ProcessMode.CONFIRM
                                : CliApplication.ProcessMode.PREVIEW;
                CliApplication.ProcessSettings settings = new CliApplication.ProcessSettings(
                        mode,
                        mylistAction,
                        renameAction,
                        moveAction,
                        fields.overrides(),
                        rules,
                        rulesOption.file,
                        refreshOption.refresh(),
                        followLinksOption.followLinks);
                CliCancellation cancellation = root.cancellation(application);
                List<CliFileResult> results = runFiles(
                        output,
                        CliOutput.ResultView.PROCESS,
                        cancellation,
                        () -> application.process(
                                paths, settings, output, question -> root.confirm(question, cancellation)));
                return resultCode(results);
            }
        }

        /** An action set by its option, or by the configuration when the option wasn't given. */
        private static CliApplication.Action action(Boolean option, String name, boolean configured) {
            if (option == null) {
                return new CliApplication.Action(configured, "config");
            }
            return new CliApplication.Action(option, option ? "--" + name : "--no-" + name);
        }

        /** Options that contradict each other are usage errors, found before any file is read. */
        private void rejectContradictions() {
            if (apply && dryRun) {
                throw usage("--apply and --dry-run contradict each other: choose one.");
            }
            if (Boolean.FALSE.equals(rename) && Boolean.TRUE.equals(move)) {
                throw usage("--no-rename and --move contradict each other: move rules apply only to files that "
                        + "are renamed.");
            }
            if (Boolean.FALSE.equals(rename) && rulesOption.file != null) {
                throw usage("--no-rename and --rules contradict each other: the rules are used only to rename.");
            }
            String field = fields.firstGiven();
            if (Boolean.FALSE.equals(mylist) && field != null) {
                throw usage("--no-mylist and " + field + " contradict each other: " + field + " sets a MyList field.");
            }
        }

        /** An option for an action the configuration turns off, and no option turns on, is a usage error too. */
        private void rejectWhatTheConfigTurnsOff(
                CliApplication.Action mylistAction, CliApplication.Action renameAction) {
            if (!renameAction.on() && Boolean.TRUE.equals(move)) {
                throw usage("--move needs renaming, which the configuration turns off (\"auto rename\"). Add "
                        + "--rename to rename and move the files.");
            }
            if (!renameAction.on() && rulesOption.file != null) {
                throw usage("--rules needs renaming, which the configuration turns off (\"auto rename\"). Add "
                        + "--rename to rename the files.");
            }
            String field = fields.firstGiven();
            if (!mylistAction.on() && field != null) {
                throw usage(field + " needs MyList, which the configuration turns off (\"add to MyList\"). Add "
                        + "--mylist to add the files.");
            }
        }

        private CommandLine.ParameterException usage(String message) {
            return new CommandLine.ParameterException(spec.commandLine(), message);
        }
    }

    @Command(
            name = "identify",
            description = "Hash each file and look it up on AniDB, storing what it reports.",
            mixinStandardHelpOptions = true)
    static final class IdentifyCommand extends FileCommand {
        @Mixin
        private RefreshOption refreshOption;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            List<Path> paths = paths(output);
            try (CliApplication application = root.open(true)) {
                List<CliFileResult> results = runFiles(
                        output,
                        CliOutput.ResultView.IDENTIFY,
                        root.cancellation(application),
                        () -> application.identify(paths, output, refreshOption.refresh()));
                return resultCode(results);
            }
        }
    }

    @Command(
            name = "rename",
            description = "Identify each file, then print the name the rules produce for it; nothing is "
                    + "renamed or moved without --apply.",
            mixinStandardHelpOptions = true)
    static final class RenameCommand extends FileCommand {
        @Option(names = "--apply", description = "Perform the renames and moves shown in the preview.")
        private boolean apply;

        @Option(
                names = "--move",
                description = "Include the move rules, so --apply relocates the files as well. Unlike process, "
                        + "rename leaves the move rules out unless this is given.")
        private boolean move;

        @Mixin
        private RulesFileOption rulesOption;

        @Mixin
        private RefreshOption refreshOption;

        @Mixin
        private FollowLinksOption followLinksOption;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            RuleDocument rules = rulesOption.read();
            List<Path> paths = paths(output);
            try (CliApplication application = root.open(true)) {
                List<CliFileResult> results = runFiles(
                        output,
                        CliOutput.ResultView.RENAME_PREVIEW,
                        root.cancellation(application),
                        () -> application.rename(
                                paths,
                                move,
                                apply,
                                rules,
                                output,
                                refreshOption.refresh(),
                                followLinksOption.followLinks));
                if (!apply && !results.isEmpty()) {
                    long changes = plannedChangeCount(results);
                    output.notice("Preview only. Run again with --apply to change " + changes + " file"
                            + (changes == 1 ? "." : "s."));
                }
                return resultCode(results);
            }
        }
    }

    @Command(
            name = "hash",
            description = "Compute file checksums locally, without contacting AniDB.",
            mixinStandardHelpOptions = true)
    static final class HashCommand extends FileCommand {
        @Option(names = "--all", description = "Compute every supported hash; ED2K is always computed.")
        private boolean all;

        @Option(names = "--crc32", description = "Also compute CRC32.")
        private boolean crc32;

        @Option(names = "--md5", description = "Also compute MD5.")
        private boolean md5;

        @Option(names = "--sha1", description = "Also compute SHA-1.")
        private boolean sha1;

        @Option(names = "--tth", description = "Also compute TTH (Tiger Tree Hash).")
        private boolean tth;

        @Override
        public Integer call() throws Exception {
            EnumSet<FileHasher.Algorithm> algorithms = EnumSet.of(FileHasher.Algorithm.ED2K);
            if (all || crc32) algorithms.add(FileHasher.Algorithm.CRC32);
            if (all || md5) algorithms.add(FileHasher.Algorithm.MD5);
            if (all || sha1) algorithms.add(FileHasher.Algorithm.SHA1);
            if (all || tth) algorithms.add(FileHasher.Algorithm.TTH);

            Cli root = root();
            CliOutput output = root.output(spec);
            List<Path> paths = paths(output);
            try (CliApplication application = root.open(false)) {
                List<CliFileResult> results = runFiles(
                        output,
                        CliOutput.ResultView.STANDARD,
                        root.cancellation(application),
                        () -> application.hash(paths, algorithms, output));
                return resultCode(results);
            }
        }
    }

    @Command(
            name = "mylist",
            description = "Add files to the AniDB MyList, remove them, or report what is there.",
            mixinStandardHelpOptions = true,
            subcommands = {MylistAddCommand.class, MylistRemoveCommand.class, MylistStatusCommand.class})
    static final class MylistCommand implements Callable<Integer> {
        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return 0;
        }
    }

    private abstract static class MylistFileCommand extends FileCommand {
        protected abstract MylistAction action();

        protected MylistOverrides overrides() {
            return MylistOverrides.none();
        }

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            List<Path> paths = paths(output);
            // mylist status only reads the database, so it must not create one.
            try (CliApplication application =
                    action() == MylistAction.STATUS ? root.openForReading() : root.open(true)) {
                List<CliFileResult> results = runFiles(
                        output,
                        CliOutput.ResultView.STANDARD,
                        root.cancellation(application),
                        () -> application.mylist(paths, action(), overrides(), output));
                return resultCode(results);
            }
        }
    }

    @Command(
            name = "add",
            description = "Make sure each file is in MyList, looking it up on AniDB first. A new entry uses the "
                    + "configured MyList settings plus any field options given. An existing entry is kept as it "
                    + "is, unless field options are given; then only those fields change.",
            mixinStandardHelpOptions = true)
    static final class MylistAddCommand extends MylistFileCommand {
        @Mixin
        private MylistFieldOptions fields;

        @Override
        protected MylistAction action() {
            return MylistAction.ADD;
        }

        @Override
        protected MylistOverrides overrides() {
            return fields.overrides();
        }
    }

    @Command(
            name = "remove",
            description = "Hash each file and remove the MyList entry AniDB has for that content; the files "
                    + "themselves are untouched.",
            mixinStandardHelpOptions = true)
    static final class MylistRemoveCommand extends MylistFileCommand {
        @Override
        protected MylistAction action() {
            return MylistAction.REMOVE;
        }
    }

    @Command(
            name = "status",
            description = "Report whether each file is in MyList, as last seen by WebAOM. Only WebAOM's "
                    + "database is read; a file it has not identified yet is reported as not cached.",
            mixinStandardHelpOptions = true)
    static final class MylistStatusCommand extends MylistFileCommand {
        @Override
        protected MylistAction action() {
            return MylistAction.STATUS;
        }
    }

    /** The MyList field flags, shared by {@code mylist add} and {@code process}. A flag not given is null. */
    static final class MylistFieldOptions {
        @Option(
                names = "--watched",
                negatable = true,
                description = "Mark the files watched, or --no-watched for unwatched.")
        Boolean watched;

        @Option(
                names = "--state",
                paramLabel = "STATE",
                description = "Where the file is kept: ${COMPLETION-CANDIDATES}.")
        MylistState state;

        @Option(names = "--source", paramLabel = "TEXT", description = "Where the file came from.")
        String source;

        @Option(names = "--storage", paramLabel = "TEXT", description = "Medium the file is kept on.")
        String storage;

        @Option(names = "--other", paramLabel = "TEXT", description = "Free-text note on the entry.")
        String other;

        MylistOverrides overrides() {
            return new MylistOverrides(watched, state == null ? null : state.apiValue, source, storage, other);
        }

        /** The first field option given, as typed, or null when none was. */
        String firstGiven() {
            if (watched != null) {
                return watched ? "--watched" : "--no-watched";
            }
            if (state != null) {
                return "--state";
            }
            if (source != null) {
                return "--source";
            }
            if (storage != null) {
                return "--storage";
            }
            return other != null ? "--other" : null;
        }
    }

    /** {@code --rules FILE}, shared by {@code rename} and {@code process}. */
    static final class RulesFileOption {
        @Option(
                names = "--rules",
                paramLabel = "FILE",
                description = "Use the rules in FILE for this run; the saved rules are not modified.")
        Path file;

        /** The rules FILE holds, or null without {@code --rules}. Called before any file is read or hashed. */
        RuleDocument read() throws CliException {
            return file == null ? null : RuleDocument.parse(readFile(file));
        }
    }

    /** {@code --refresh}, shared by the commands that identify files. */
    static final class RefreshOption {
        @Option(
                names = "--refresh",
                description = "Re-hash the files and look them up again, replacing the stored result.")
        boolean refresh;

        CliApplication.Refresh refresh() {
            return refresh ? CliApplication.Refresh.FULL : CliApplication.Refresh.NONE;
        }
    }

    /** {@code --follow-links}, shared by the commands that rename files. */
    static final class FollowLinksOption {
        @Option(
                names = "--follow-links",
                description = "Rename the files symlinks point to, with their companions, and scan linked "
                        + "directories. Without it, a file symlink is renamed in its own directory, never moved, "
                        + "and directory symlinks are skipped.")
        boolean followLinks;
    }

    enum MylistState {
        UNKNOWN(0),
        HDD(1),
        CD(2),
        DELETED(3),
        REMOTE(4);

        private final int apiValue;

        MylistState(int apiValue) {
            this.apiValue = apiValue;
        }

        /** The state's number in AniDB's API and in the configuration. */
        int apiValue() {
            return apiValue;
        }
    }

    @Command(
            name = "jobs",
            description = "List, inspect and forget the files in the desktop app's Jobs list. Only WebAOM's "
                    + "database is read: AniDB is never contacted and no file is touched.",
            mixinStandardHelpOptions = true,
            subcommands = {JobsListCommand.class, JobsShowCommand.class, JobsForgetCommand.class})
    static final class JobsCommand implements Callable<Integer> {
        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return 0;
        }
    }

    @Command(
            name = "list",
            description = "Print each stored job's ID, status and stored path. JSON gives one object per job.",
            mixinStandardHelpOptions = true)
    static final class JobsListCommand extends DataCommand {
        @Option(
                names = "--status",
                paramLabel = "STATUS",
                description = "Only jobs with this status: ${COMPLETION-CANDIDATES}.")
        private StoredJobs.State status;

        @Option(
                names = "--anime",
                paramLabel = "REGEX",
                description =
                        "Only jobs whose anime has a romaji, kanji or English title REGEX matches, ignoring " + "case.")
        private String anime;

        @Option(names = "--missing", description = "Only jobs whose file is no longer at its stored path.")
        private boolean missing;

        @Override
        public Integer call() throws Exception {
            Pattern animePattern = animePattern();
            Cli root = root();
            try (CliApplication application = root.openForReading()) {
                CliOutput output = root.output(spec);
                for (Job job : StoredJobs.read().all()) {
                    if ((status == null || StoredJobs.state(job) == status)
                            && (animePattern == null || StoredJobs.animeMatches(job, animePattern))
                            && (!missing || StoredJobs.missing(job))) {
                        output.printJobRow(job);
                    }
                }
                output.finishRecords();
                return 0;
            }
        }

        private Pattern animePattern() {
            if (anime == null) {
                return null;
            }
            try {
                return Pattern.compile(anime, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            } catch (PatternSyntaxException exception) {
                throw new CommandLine.ParameterException(
                        spec.commandLine(), "Invalid --anime pattern: " + exception.getDescription() + ".");
            }
        }
    }

    @Command(
            name = "show",
            description = "Print what the desktop app's info pane shows for one stored job: anime, episode, group, "
                    + "hashes, AniDB IDs, the MyList entry and AniDB links. JSON gives the full record.",
            mixinStandardHelpOptions = true)
    static final class JobsShowCommand extends DataCommand {
        @Parameters(
                paramLabel = "PATH|ID",
                description = "A path as stored, even if the file is gone, or a job ID from 'jobs list' (at least "
                        + StoredJobs.MINIMUM_ID_PREFIX + " characters of it).")
        private String reference;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            try (CliApplication application = root.openForReading()) {
                CliOutput output = root.output(spec);
                output.printJob(StoredJobs.read().find(reference));
                output.finishRecords();
                return 0;
            }
        }
    }

    @Command(
            name = "forget",
            description = "Remove jobs from the Jobs list, as the desktop app's \"Remove from Jobs\" does. The files "
                    + "and their MyList entries are left as they are.",
            mixinStandardHelpOptions = true)
    static final class JobsForgetCommand extends DataCommand {
        @Parameters(
                arity = "1..*",
                paramLabel = "PATH|ID",
                description = "Paths as stored, even if the files are gone, or job IDs from 'jobs list'.")
        private List<String> references = List.of();

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            try (CliApplication application = root.openExisting()) {
                CliOutput output = root.output(spec);
                StoredJobs stored = StoredJobs.read();
                boolean failed = false;
                for (String reference : references) {
                    Job job = null;
                    String failure;
                    try {
                        job = stored.find(reference);
                        failure = StoredJobs.forget(job)
                                ? null
                                : "Could not update the WebAOM database for " + reference + ".";
                    } catch (CliException exception) {
                        failure = exception.getMessage();
                    }
                    failed |= failure != null;
                    output.printForgotten(reference, job, failure);
                }
                output.finishRecords();
                return failed ? CliExitCode.FAILED : CliExitCode.OK;
            }
        }
    }

    @Command(
            name = "rules",
            description = "Inspect, edit, and validate the rename and move rules.",
            mixinStandardHelpOptions = true,
            subcommands = {
                RulesShowCommand.class,
                RulesEditCommand.class,
                RulesSetCommand.class,
                RulesCheckCommand.class
            })
    static final class RulesCommand implements Callable<Integer> {
        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return 0;
        }
    }

    private abstract static class SimpleCommand implements Callable<Integer> {
        @Spec
        protected CommandSpec spec;

        protected Cli root() {
            return Cli.root(spec);
        }
    }

    /** A command that prints data other than file results: one record per logical result in JSON. */
    private abstract static class DataCommand extends SimpleCommand implements PrintsData {
        @Mixin
        private FormatOption formatOption;

        @Override
        public FormatOption formatOption() {
            return formatOption;
        }
    }

    @Command(
            name = "show",
            description = "Print the active rules, in the format 'rules edit' and 'rename --rules' expect. JSON "
                    + "gives one object per section.",
            mixinStandardHelpOptions = true)
    static final class RulesShowCommand extends DataCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                RuleDocument rules = RuleDocument.fromRules(application.rules());
                if (output.isTable()) {
                    output.printText(rules.format());
                } else {
                    output.printRuleSection("rename", rules.renameRules());
                    output.printRuleSection("move", rules.moveRules());
                    output.finishRecords();
                }
                return 0;
            }
        }
    }

    @Command(
            name = "check",
            description = "Validate a rules file, or the active rules, naming every bad line. JSON gives one "
                    + "object per problem.",
            mixinStandardHelpOptions = true)
    static final class RulesCheckCommand extends DataCommand {
        @Parameters(
                arity = "0..1",
                paramLabel = "FILE",
                description = "Rules document to validate (default: the active rules).")
        private Path rulesFile;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            String text;
            if (rulesFile != null) {
                text = readFile(rulesFile);
            } else {
                try (CliApplication application = root.open(false)) {
                    text = RuleDocument.fromRules(application.rules()).format();
                }
            }
            if (output.isTable()) {
                RuleDocument.parse(text);
                output.printSuccess("Rules are valid.");
                return 0;
            }
            List<RuleDocument.Problem> problems = RuleDocument.problems(text);
            problems.forEach(output::printRuleProblem);
            output.finishRecords();
            if (!problems.isEmpty()) {
                throw new CliException(
                        "Rules are invalid: " + problems.size() + (problems.size() == 1 ? " problem." : " problems."),
                        CliExitCode.FAILED);
            }
            output.notice("Rules are valid.");
            return 0;
        }
    }

    @Command(
            name = "set",
            description = "Validate a rules document and save it as the active rules, without an editor.",
            mixinStandardHelpOptions = true)
    static final class RulesSetCommand extends SimpleCommand {
        @Parameters(
                paramLabel = "FILE",
                description = "Rules document in the format 'rules show' prints; - reads standard input.")
        private String rulesFile;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            // Invalid rules fail here, before the configuration is opened, so the saved rules stay as they were.
            RuleDocument document = RuleDocument.parse(root.readInput(rulesFile));
            try (CliApplication application = root.open(false)) {
                application.rules().setRenameRules(document.renameRules());
                application.rules().setMoveRules(document.moveRules());
                application.rules().saveToOptions(application.options());
                if (!application.options().saveToFileUnchecked()) {
                    throw new CliException("Could not save the WebAOM configuration.", CliExitCode.NEEDS_USER);
                }
            }
            output.printSuccess("Rules saved.");
            return 0;
        }
    }

    @Command(
            name = "edit",
            description = "Edit the active rules in VISUAL, EDITOR, or the default editor, saving them back if valid.",
            mixinStandardHelpOptions = true)
    static final class RulesEditCommand extends SimpleCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                Path temporary = Files.createTempFile("webaom-rules-", ".conf");
                editRules(application, output, temporary, RulesEditCommand::runEditor);
            }
            return 0;
        }

        static void editRules(CliApplication application, CliOutput output, Path temporary, RulesEditor rulesEditor)
                throws Exception {
            boolean keepTemporary = false;
            try {
                Files.writeString(
                        temporary, RuleDocument.fromRules(application.rules()).format(), StandardCharsets.UTF_8);
                keepTemporary = true;
                try {
                    rulesEditor.edit(temporary);
                } catch (Exception exception) {
                    if (exception instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    int exitCode = exception instanceof CliException cliException
                            ? cliException.exitCode()
                            : CliExitCode.FAILED;
                    throw CliException.withPath(
                            "Editor failed; your rules file was kept at "
                                    + temporary
                                    + System.lineSeparator()
                                    + exception.getMessage(),
                            exitCode,
                            exception,
                            temporary);
                }
                RuleDocument edited;
                try {
                    edited = RuleDocument.parse(Files.readString(temporary, StandardCharsets.UTF_8));
                } catch (IllegalArgumentException exception) {
                    throw CliException.withPath(
                            "Rules are invalid; your edited file was kept at "
                                    + temporary
                                    + System.lineSeparator()
                                    + exception.getMessage(),
                            CliExitCode.FAILED,
                            exception,
                            temporary);
                }
                application.rules().setRenameRules(edited.renameRules());
                application.rules().setMoveRules(edited.moveRules());
                application.rules().saveToOptions(application.options());
                // Another process (the desktop app, another rules edit) may have saved the rules while the editor
                // was open. Neither version wins silently: the edited file stays for the user to merge.
                Options.SaveResult saved = application.options().saveToFileUncheckedUnlessConflicting();
                if (saved == Options.SaveResult.CONFLICT) {
                    throw CliException.withPath(
                            "The rules were changed elsewhere while you were editing, so yours were not saved; your "
                                    + "edited file was kept at " + temporary + ". Run `"
                                    + LaunchedCommand.command("rules edit", application.options())
                                    + "` again and copy your changes in.",
                            CliExitCode.NEEDS_USER,
                            null,
                            temporary);
                }
                if (saved != Options.SaveResult.SAVED) {
                    throw CliException.withPath(
                            "Could not save the WebAOM configuration; your edited file was kept at " + temporary,
                            CliExitCode.NEEDS_USER,
                            null,
                            temporary);
                }
                keepTemporary = false;
                output.printSuccess("Rules saved.");
            } finally {
                if (!keepTemporary) {
                    Files.deleteIfExists(temporary);
                }
            }
        }

        @FunctionalInterface
        interface RulesEditor {
            void edit(Path file) throws Exception;
        }

        private static void runEditor(Path file) throws IOException, InterruptedException, CliException {
            String editor = firstNonBlank(System.getenv("VISUAL"), System.getenv("EDITOR"));
            Process process;
            if (editor != null) {
                if (isWindows()) {
                    process = new ProcessBuilder(windowsEditorCommand(editor, file))
                            .inheritIO()
                            .start();
                } else {
                    process = new ProcessBuilder("/bin/sh", "-c", editor + " \"$1\"", "webaom-editor", file.toString())
                            .inheritIO()
                            .start();
                }
            } else if (isWindows()) {
                process = new ProcessBuilder("notepad", file.toString())
                        .inheritIO()
                        .start();
            } else {
                process = new ProcessBuilder("vi", file.toString()).inheritIO().start();
            }
            int exit = process.waitFor();
            if (exit != 0) {
                throw new CliException("Editor exited with status " + exit + ".", CliExitCode.FAILED);
            }
        }

        static List<String> windowsEditorCommand(String editor, Path file) throws CliException {
            List<String> command = new ArrayList<>();
            StringBuilder argument = new StringBuilder();
            boolean quoted = false;
            boolean argumentStarted = false;
            for (int index = 0; index < editor.length(); index++) {
                char current = editor.charAt(index);
                if (current == '"') {
                    quoted = !quoted;
                    argumentStarted = true;
                } else if (Character.isWhitespace(current) && !quoted) {
                    if (argumentStarted) {
                        command.add(argument.toString());
                        argument.setLength(0);
                        argumentStarted = false;
                    }
                } else {
                    argument.append(current);
                    argumentStarted = true;
                }
            }
            if (quoted) {
                throw new CliException("VISUAL or EDITOR contains an unmatched quote.", CliExitCode.USAGE);
            }
            if (argumentStarted) {
                command.add(argument.toString());
            }
            if (command.isEmpty()) {
                throw new CliException("VISUAL or EDITOR does not contain an editor command.", CliExitCode.USAGE);
            }
            command.add(file.toString());
            return command;
        }
    }

    @Command(
            name = "config",
            description = "Report the settings in effect and where they are stored, and change them by name.",
            mixinStandardHelpOptions = true,
            subcommands = {
                ConfigShowCommand.class,
                ConfigPathCommand.class,
                ConfigGetCommand.class,
                ConfigSetCommand.class,
                ConfigKeysCommand.class
            })
    static final class ConfigCommand implements Callable<Integer> {
        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return 0;
        }
    }

    @Command(
            name = "show",
            description =
                    "Print the effective settings; no credentials are shown. JSON gives one object per " + "setting.",
            mixinStandardHelpOptions = true)
    static final class ConfigShowCommand extends DataCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            try (CliApplication application = root.open(false)) {
                Options options = application.options();
                CliOutput output = root.output(spec);
                output.printSetting("configuration", "Configuration", Path.of(options.getFilePath()));
                // Names the active rules, as the process header does, so a new machine shows whether they came along.
                output.printSetting(
                        "rules",
                        "Rules",
                        "rename: "
                                + CliApplication.rulesLabel(application.rules().getRenameRules(), null, true)
                                + " | move: "
                                + CliApplication.rulesLabel(application.rules().getMoveRules(), null, false));
                application.explainInactiveRenameRules(output);
                output.printSetting(
                        "anidb.host", "AniDB host", valueOr(options.getString(Options.STR_HOST_URL), "api.anidb.net"));
                output.printSetting(
                        "rename.auto", "Automatic GUI rename", options.getBoolean(Options.BOOL_AUTO_RENAME));
                output.printSetting(
                        "mylist.add", "Automatic GUI MyList add", options.getBoolean(Options.BOOL_ADD_FILE));
                printDatabase(output, options);
                output.finishRecords();
                return 0;
            }
        }
    }

    @Command(
            name = "path",
            description = "Print the configuration file and database in use.",
            mixinStandardHelpOptions = true)
    static final class ConfigPathCommand extends DataCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            try (CliApplication application = root.open(false)) {
                Options options = application.options();
                CliOutput output = root.output(spec);
                output.printSetting("configuration", "Configuration", Path.of(options.getFilePath()));
                printDatabase(output, options);
                output.finishRecords();
                return 0;
            }
        }
    }

    @Command(
            name = "get",
            description = "Print one setting's value; database.url is redacted. 'config keys' lists the settings.",
            mixinStandardHelpOptions = true)
    static final class ConfigGetCommand extends DataCommand {
        @Parameters(paramLabel = "KEY", description = "Setting name, such as anidb.delay.")
        private String key;

        @Override
        public Integer call() throws Exception {
            ConfigKeys.Key setting = configKey(key, root().configPath);
            Cli root = root();
            try (CliApplication application = root.open(false)) {
                CliOutput output = root.output(spec);
                output.printConfigValue(setting.name(), setting.get(application.options()));
                output.finishRecords();
                return 0;
            }
        }
    }

    @Command(
            name = "set",
            description = "Change one setting, checking the value first. Only that setting is written; the "
                    + "desktop app reads it the next time it starts.",
            mixinStandardHelpOptions = true)
    static final class ConfigSetCommand extends SimpleCommand {
        @Parameters(index = "0", paramLabel = "KEY", description = "Setting name, such as anidb.delay.")
        private String key;

        @Parameters(index = "1", paramLabel = "VALUE", description = "New value, as 'config keys' describes it.")
        private String value;

        @Override
        public Integer call() throws Exception {
            ConfigKeys.Key setting = configKey(key, root().configPath);
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                Options options = application.options();
                try {
                    setting.set(options, value);
                } catch (IllegalArgumentException exception) {
                    throw new CliException(exception.getMessage(), CliExitCode.USAGE, exception);
                }
                if (!options.saveToFileUnchecked()) {
                    throw new CliException("Could not save the WebAOM configuration.", CliExitCode.NEEDS_USER);
                }
                Object stored = setting.get(options);
                output.printSuccess(
                        "Set " + setting.name() + " to " + ("".equals(stored) ? "\"\"" : String.valueOf(stored)) + ".");
                return 0;
            }
        }
    }

    @Command(
            name = "keys",
            description = "List the settings 'config get' and 'config set' accept, with their types and current "
                    + "values. JSON gives one object per setting.",
            mixinStandardHelpOptions = true)
    static final class ConfigKeysCommand extends DataCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            try (CliApplication application = root.open(false)) {
                CliOutput output = root.output(spec);
                for (ConfigKeys.Key setting : ConfigKeys.KEYS) {
                    output.printConfigKey(
                            setting.name(), setting.type(), setting.get(application.options()), setting.description());
                }
                output.finishRecords();
                return 0;
            }
        }
    }

    /** The setting called {@code name}; an unknown name is a usage error that says where to look. */
    private static ConfigKeys.Key configKey(String name, Path profile) throws CliException {
        try {
            return ConfigKeys.find(name, profile);
        } catch (IllegalArgumentException exception) {
            throw new CliException(exception.getMessage(), CliExitCode.USAGE, exception);
        }
    }

    /** The database in use: its file for the embedded one, the redacted URL otherwise. */
    private static void printDatabase(CliOutput output, Options options) {
        Path databasePath = databasePath(options);
        output.printSetting("database", "Database", databasePath == null ? databaseLocation(options) : databasePath);
    }

    private static Path databasePath(Options options) {
        return valueOr(options.getString(Options.STR_DATABASE_URL), null) == null
                ? Path.of(PlatformPaths.getDefaultEmbeddedDatabasePath())
                : null;
    }

    static String databaseLocation(Options options) {
        String configured = valueOr(options.getString(Options.STR_DATABASE_URL), null);
        if (configured == null) {
            return PlatformPaths.getDefaultEmbeddedDatabasePath().toString();
        }
        // DatabaseManager takes everything after &password= literally, including apparent URL delimiters.
        return configured
                .replaceFirst(
                        "(?is)([?&;][^=&;]*(?:password|passwd|passphrase|secret|token)[^=&;]*=).*", "$1<redacted>")
                .replaceFirst("(?i)(jdbc:[^:]+://)[^/]+@", "$1<redacted>@")
                .replaceAll("(?i)([?&;]user=)[^&]*", "$1<redacted>");
    }

    @Command(
            name = "login",
            description = "Check AniDB credentials with AniDB, then save them in the configuration. Prompts for "
                    + "whatever the options don't give; with --password-file it runs without a terminal. "
                    + "WEBAOM_USERNAME, WEBAOM_PASSWORD and WEBAOM_API_KEY are ignored here.",
            mixinStandardHelpOptions = true)
    static final class LoginCommand extends SimpleCommand {
        @Option(names = "--username", paramLabel = "NAME", description = "AniDB username.")
        private String username;

        @Option(
                names = "--password-file",
                paramLabel = "FILE",
                description = "Read the password from the first line of FILE; - reads standard input. Needs "
                        + "--username. Keeps the password out of the command line.")
        private String passwordFile;

        @Option(
                names = "--api-key-file",
                paramLabel = "FILE",
                description = "Read the UDP API key from the first line of FILE; - reads standard input. It is the UDP"
                    + " API Key set in your AniDB profile settings: with it AniDB encrypts the connection, so it must"
                    + " match the key set there. Without it, --password-file stores no key and the connection is not"
                    + " encrypted.")
        private String apiKeyFile;

        @Option(
                names = "--no-verify",
                description = "Save without checking the login with AniDB, for setting up a machine while AniDB "
                        + "is down.")
        private boolean noVerify;

        @Override
        public Integer call() throws Exception {
            if ("-".equals(passwordFile) && "-".equals(apiKeyFile)) {
                throw new CliException(
                        "Only one of --password-file and --api-key-file can read standard input (-).",
                        CliExitCode.USAGE);
            }
            if (passwordFile != null && (username == null || username.isBlank())) {
                throw new CliException("--password-file needs --username.", CliExitCode.USAGE);
            }
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                explain(output, application.options());
                UserPass credentials = passwordFile == null ? promptForCredentials(root) : credentialsFromFiles(root);
                if (!noVerify) {
                    verify(application, credentials);
                }
                saveLogin(application.options(), credentials.get(true), true);
                output.printSuccess(
                        noVerify
                                ? "Credentials saved for " + credentials.username + ", not checked with AniDB."
                                : "Authenticated as " + credentials.username + ". Credentials saved.");
                return 0;
            } catch (CliPrompt.Cancelled cancelled) {
                throw CliException.cancelled("Login cancelled.", cancelled.exitCode());
            }
        }

        /** What saving a login does, said before anything is asked. */
        private static void explain(CliOutput output, Options options) {
            output.notice(
                    "WebAOM saves your AniDB login in " + options.getFilePath() + ", shared with the desktop app.");
            output.notice("This also turns on \"store password\" in the desktop app.");
            output.notice("The password is obscured, not securely encrypted: anyone who can read that file as you "
                    + "can recover it.");
        }

        /**
         * Logs in with the credentials about to be saved. Whatever stops that, AniDB's answer or no answer, leaves
         * the saved login as it was; only a rejection needs the user to type something else.
         */
        private static void verify(CliApplication application, UserPass credentials) throws CliException {
            try {
                application.verifyLogin(credentials);
            } catch (CliException exception) {
                String message = exception.getMessage() + " Your saved login was not changed.";
                if (exception.exitCode() == CliExitCode.UNAVAILABLE || exception.exitCode() == CliExitCode.BANNED) {
                    message = "Verification unavailable: " + message + " To save it without checking, run `"
                            + LaunchedCommand.command("login --no-verify", application.options()) + "`.";
                }
                throw new CliException(message, exception.exitCode(), exception);
            }
        }

        private UserPass promptForCredentials(Cli root) throws Exception {
            try (CliInput input = root.openPrompt("Login")) {
                String name = username;
                if (name == null || name.isBlank()) {
                    String current = AppContext.userPass.username;
                    String prompt = current == null || current.isBlank()
                            ? "AniDB username: "
                            : "AniDB username [" + current + "]: ";
                    name = input.readLine(prompt);
                    if (name == null || name.isBlank()) {
                        name = current;
                    }
                }
                String password = input.readSecret("AniDB password (hidden): ");
                String apiKey = apiKeyFile == null
                        ? input.readSecret("AniDB UDP API key (optional: encrypts the connection and must match the "
                                + "UDP API Key in your AniDB profile settings; Enter to skip): ")
                        : firstLine(root.readInput(apiKeyFile));
                return requireComplete(name, password, apiKey);
            }
        }

        private UserPass credentialsFromFiles(Cli root) throws CliException {
            String password = firstLine(root.readInput(passwordFile));
            String apiKey = apiKeyFile == null ? null : firstLine(root.readInput(apiKeyFile));
            return requireComplete(username, password, apiKey);
        }

        private static UserPass requireComplete(String name, String password, String apiKey) throws CliException {
            if (name == null || name.isBlank() || password == null || password.isBlank()) {
                throw new CliException("Username and password are required.", CliExitCode.USAGE);
            }
            return new UserPass(name, password, apiKey == null || apiKey.isBlank() ? null : apiKey);
        }

        /** A secret file holds one line; the line break that ends it is not part of the secret. */
        private static String firstLine(String content) {
            return content.lines().findFirst().orElse("");
        }
    }

    private static void saveLogin(Options options, String value, boolean store) throws CliException {
        Options.SaveResult result = options.saveLogin(value, store);
        if (result == Options.SaveResult.CONFLICT) {
            throw new CliException(
                    "The saved login changed elsewhere. Check the current login and try again.",
                    CliExitCode.NEEDS_USER);
        }
        if (result != Options.SaveResult.SAVED) {
            throw new CliException("Could not save the WebAOM configuration.", CliExitCode.NEEDS_USER);
        }
    }

    @Command(
            name = "logout",
            description = "Remove the saved AniDB password and API key from the configuration, and turn off "
                    + "\"store password\" in the desktop app. The username is kept.",
            mixinStandardHelpOptions = true)
    static final class LogoutCommand extends SimpleCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                Options options = application.options();
                String stored = options.existsOnDisk() ? options.getString(Options.STR_USERNAME) : null;
                String username = stored == null ? "" : stored.split(":", -1)[0];
                if (stored == null || stored.equals(username)) {
                    output.printSuccess("No AniDB password is saved.");
                    return 0;
                }
                saveLogin(options, username, false);
                output.printSuccess("Logged out: removed the saved AniDB password and API key"
                        + (username.isBlank() ? "." : " for " + username + "."));
                return 0;
            }
        }
    }

    @Command(
            name = "doctor",
            description = "Check the configuration, database, credentials, and AniDB login. JSON gives one "
                    + "object per check.",
            mixinStandardHelpOptions = true)
    static final class DoctorCommand extends DataCommand {
        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                boolean healthy = application.doctor(output);
                output.finishRecords();
                return healthy ? CliExitCode.OK : CliExitCode.FAILED;
            }
        }
    }

    @Command(
            name = "db",
            description = "Manage the database shared with the desktop application.",
            mixinStandardHelpOptions = true,
            subcommands = {DbUpgradeCommand.class})
    static final class DbCommand implements Callable<Integer> {
        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            spec.commandLine().usage(spec.commandLine().getOut());
            return 0;
        }
    }

    @Command(
            name = "upgrade",
            description = "Upgrade the schema to the version this build requires. One-way; back up first.",
            mixinStandardHelpOptions = true)
    static final class DbUpgradeCommand extends SimpleCommand {
        @Option(names = "--yes", description = "Confirm the upgrade without prompting.")
        private boolean yes;

        @Override
        public Integer call() throws Exception {
            Cli root = root();
            CliOutput output = root.output(spec);
            try (CliApplication application = root.open(false)) {
                application.setConsoleReader(root::readConfirmation);
                // A declined upgrade leaves a database that still needs a person's consent.
                return application.upgradeDatabase(output, yes) ? CliExitCode.OK : CliExitCode.NEEDS_USER;
            }
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
