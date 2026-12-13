package liveplugin.implementation

import java.util.concurrent.CompletableFuture

class ShellCommands {
	static Map execute(String fullCommand) {
		fullCommand.split(" ").toList().with { execute(it.head(), it.tail()) }
	}

	static Map execute(String command, String parameters) {
		execute(command, parameters.split(" ").toList())
	}

	static Map execute(String command, Collection<String> parameters) {
		def process = new ProcessBuilder(command, *parameters.toArray()).start()
		def stdout = CompletableFuture.supplyAsync { process.inputStream.text }
		def stderr = CompletableFuture.supplyAsync { process.errorStream.text }
		def exitCode = process.waitFor()
		[exitCode: exitCode, stdout: stdout.get(), stderr: stderr.get()]
	}
}
