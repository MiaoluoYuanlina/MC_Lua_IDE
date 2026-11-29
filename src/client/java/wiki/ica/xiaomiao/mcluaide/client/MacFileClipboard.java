package wiki.ica.xiaomiao.mcluaide.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static wiki.ica.xiaomiao.mcluaide.network.LuaFileTransfer.JSON;

/** Uses AppKit's general pasteboard from the system JXA runner. Paths are passed as data on stdin. */
final class MacFileClipboard {
	private static final String SCRIPT = """
			ObjC.import('AppKit');
			const fileType = 'public.file-url';
			const marker = 'wiki.ica.mc-lua-ide.file-transfer';
			function unwrap(value) { return ObjC.unwrap(value); }
			function snapshot(board) {
			    const paths = [];
			    let token = '', cut = false;
			    const items = board.pasteboardItems;
			    for (let i = 0; items && i < items.count; i++) {
			        const item = items.objectAtIndex(i);
			        const uri = unwrap(item.stringForType(fileType));
			        if (uri) {
			            const url = $.NSURL.URLWithString(uri);
			            if (url.isFileURL) paths.push(unwrap(url.path));
			        }
			        const transfer = unwrap(item.stringForType(marker));
			        if (transfer) {
			            const fields = transfer.split('\\n');
			            cut = fields[0] === 'cut';
			            token = fields[1] || '';
			        }
			    }
			    if (paths.length === 0) {
			        const property = board.propertyListForType('NSFilenamesPboardType');
			        if (property) {
			            const legacy = ObjC.deepUnwrap(property);
			            if (Array.isArray(legacy)) legacy.forEach(path => paths.push(path));
			        }
			    }
			    return {paths, cut, token};
			}
			function run(argv) {
			    const board = $.NSPasteboard.generalPasteboard;
			    if (argv[0] === 'read') return JSON.stringify(snapshot(board));
			    const data = $.NSFileHandle.fileHandleWithStandardInput.readDataToEndOfFile;
			    const request = JSON.parse(unwrap($.NSString.alloc.initWithDataEncoding(data, $.NSUTF8StringEncoding)));
			    if (argv[0] === 'clear') {
			        const change = board.changeCount;
			        const current = snapshot(board);
			        if (current.cut === request.cut && current.token === request.token
			                && JSON.stringify(current.paths) === JSON.stringify(request.paths)
			                && board.changeCount === change) board.clearContents;
			        return '';
			    }
			    const items = $.NSMutableArray.array;
			    request.paths.forEach((path, i) => {
			        const item = $.NSPasteboardItem.alloc.init;
			        item.setStringForType($.NSURL.fileURLWithPath(path).absoluteString, fileType);
			        if (i === 0 && request.token)
			            item.setStringForType((request.cut ? 'cut' : 'copy') + '\\n' + request.token, marker);
			        items.addObject(item);
			    });
			    board.clearContents;
			    if (!board.writeObjects(items)) throw Error('Could not publish file URLs to Finder');
			    return '';
			}
			""";

	private record Snapshot(List<String> paths, boolean cut, String token) { }

	private MacFileClipboard() { }

	static SystemFileClipboard.Files read() throws IOException {
		var snapshot = JSON.fromJson(invoke("read", null), Snapshot.class);
		if (snapshot == null || snapshot.paths() == null) return SystemFileClipboard.Files.empty();
		return new SystemFileClipboard.Files(snapshot.paths().stream().map(Path::of).filter(Path::isAbsolute).toList(),
				snapshot.cut(), snapshot.token());
	}

	static void write(SystemFileClipboard.Files files) throws IOException { invoke("write", snapshot(files)); }
	static void clearIfCurrent(SystemFileClipboard.Files files) throws IOException { invoke("clear", snapshot(files)); }

	private static Snapshot snapshot(SystemFileClipboard.Files files) {
		return new Snapshot(files.paths().stream().map(path -> path.toAbsolutePath().toString()).toList(), files.cut(), files.token());
	}

	private static String invoke(String action, Snapshot data) throws IOException {
		Process process = new ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", SCRIPT, action)
				.redirectErrorStream(true).start();
		var response = CompletableFuture.supplyAsync(() -> {
			try (var input = process.getInputStream()) { return input.readNBytes(2 * 1024 * 1024); }
			catch (IOException error) { throw new java.io.UncheckedIOException(error); }
		});
		try {
			try (var input = process.getOutputStream()) {
				if (data != null) input.write(JSON.toJson(data).getBytes(StandardCharsets.UTF_8));
			}
			if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Finder 剪贴板响应超时");
			String result = new String(response.get(1, TimeUnit.SECONDS), StandardCharsets.UTF_8).strip();
			if (process.exitValue() != 0) throw new IOException("Finder 剪贴板读取或写入失败：" + result);
			return result;
		} catch (InterruptedException error) {
			Thread.currentThread().interrupt();
			throw new IOException("Finder 剪贴板操作已中断", error);
		} catch (ExecutionException | TimeoutException error) {
			throw new IOException("无法读取 Finder 剪贴板响应", error);
		} finally { if (process.isAlive()) process.destroyForcibly(); }
	}
}
