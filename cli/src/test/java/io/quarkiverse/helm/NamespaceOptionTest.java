package io.quarkiverse.helm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import picocli.CommandLine;

class NamespaceOptionTest {

    @Test
    void namespaceWithoutValueIsRejected() {
        for (String command : new String[] { "install", "upgrade", "uninstall" }) {
            assertThrows(CommandLine.MissingParameterException.class,
                    () -> new CommandLine(new HelmCommand()).parseArgs(command, "-n"),
                    command + " -n");
            assertThrows(CommandLine.MissingParameterException.class,
                    () -> new CommandLine(new HelmCommand()).parseArgs(command, "--namespace"),
                    command + " --namespace");
        }
    }

    @Test
    void namespaceWithValueIsAccepted() {
        for (String command : new String[] { "install", "upgrade", "uninstall" }) {
            CommandLine.ParseResult result = new CommandLine(new HelmCommand()).parseArgs(command, "-n", "demo");
            assertEquals(true, result.hasSubcommand());
        }
    }
}
