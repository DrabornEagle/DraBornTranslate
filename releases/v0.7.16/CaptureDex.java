// SPDX-License-Identifier: AGPL-3.0-only
import java.io.File;
import java.util.Set;
import java.util.TreeSet;
import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.DexFile;
import org.jf.dexlib2.writer.pool.DexPool;

/** Remove the old capture classes before adding the rebuilt version to its own DEX. */
final class CaptureDex {
    private static final String PREFIX = "Lcom/draborneagle/draborntranslate/";
    private static final Set<String> REPLACED = Set.of("CaptureInbox", "CaptureInboxActivity",
            "CaptureInboxActivityKt", "CaptureInboxJob", "SavedCapture", "CaptureFrame", "FocusTranslator");

    public static void main(String[] args) throws Exception {
        DexFile source = DexFileFactory.loadDexFile(new File(args[0]), Opcodes.forApi(29));
        DexPool pool = new DexPool(source.getOpcodes());
        Set<String> found = new TreeSet<>();
        for (ClassDef clazz : source.getClasses()) {
            String descriptor = clazz.getType();
            if (descriptor.startsWith(PREFIX)) {
                String tail = descriptor.substring(PREFIX.length(), descriptor.length() - 1);
                String outer = tail.split("\\$", 2)[0];
                if (REPLACED.contains(outer)) {
                    found.add(outer);
                    continue;
                }
            }
            pool.internClass(clazz);
        }
        if (!found.equals(REPLACED)) throw new IllegalArgumentException("Unexpected base APK classes: " + found);
        pool.writeTo(new org.jf.dexlib2.writer.io.FileDataStore(new File(args[1])));
    }
}
