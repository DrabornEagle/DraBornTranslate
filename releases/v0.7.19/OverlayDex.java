// SPDX-License-Identifier: AGPL-3.0-only
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.DexFile;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.immutable.ImmutableDexFile;
import org.jf.dexlib2.util.ReferenceUtil;
import org.jf.dexlib2.writer.pool.DexPool;

final class OverlayDex {
    private static final String APP = "Lcom/draborneagle/draborntranslate/";

    private static boolean replaced(String type) {
        if (type.startsWith(APP + "liveaudio/")) return true;
        for (String family : List.of("TozTranslationModel", "GameTranslatorEngine")) {
            if (type.equals(APP + family + ";") || type.startsWith(APP + family + "$")) return true;
        }
        return false;
    }

    private static List<Path> dexes(Path dir) throws Exception {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().matches("classes([0-9]+)?\\.dex")).sorted().toList();
        }
    }

    private static DexFile read(Path file) throws Exception {
        return DexFileFactory.loadDexFile(file.toFile(), Opcodes.forApi(29));
    }

    private static Map<String, ClassDef> classes(Path dir) throws Exception {
        Map<String, ClassDef> types = new HashMap<>();
        for (Path file : dexes(dir)) {
            for (ClassDef type : read(file).getClasses()) {
                if (types.put(type.getType(), type) != null) {
                    throw new IllegalStateException("Duplicate definition: " + type.getType());
                }
            }
        }
        return types;
    }

    private static void filter(Path base, Path output) throws Exception {
        for (Path file : dexes(base)) {
            DexFile dex = read(file);
            List<ClassDef> keep = new ArrayList<>();
            for (ClassDef type : dex.getClasses()) if (!replaced(type.getType())) keep.add(type);
            if (keep.isEmpty()) continue;
            Path dest = output.resolve(file.getFileName());
            if (keep.size() == dex.getClasses().size()) Files.copy(file, dest);
            else DexPool.writeTo(dest.toString(), new ImmutableDexFile(dex.getOpcodes(), keep));
        }
    }

    private static Set<String> methodDescriptors(ClassDef type) {
        Set<String> signatures = new HashSet<>();
        if (type != null) for (var method : type.getMethods()) signatures.add(ReferenceUtil.getMethodDescriptor(method));
        return signatures;
    }

    private static void verify(Path base, Path output) throws Exception {
        Map<String, ClassDef> before = classes(base);
        Map<String, ClassDef> after = classes(output);
        for (String type : before.keySet()) {
            if (!replaced(type) && !after.containsKey(type)) throw new IllegalStateException("Missing: " + type);
        }
        for (String type : after.keySet()) {
            if (!replaced(type) && !before.containsKey(type)) throw new IllegalStateException("Unrelated addition: " + type);
        }
        for (String suffix : List.of("liveaudio/LiveAudioEntry;", "liveaudio/LiveAudioService;", "liveaudio/SpeechEvidence;",
                "GameTranslatorEngine$Companion;", "TozTranslationModel;")) {
            if (!after.containsKey(APP + suffix)) throw new IllegalStateException("Missing update: " + suffix);
        }
        Map<String, Set<String>> oldMethods = new HashMap<>();
        Map<String, Set<String>> newMethods = new HashMap<>();
        int calls = 0;
        for (ClassDef type : after.values()) {
            for (var method : type.getMethods()) {
                if (method.getImplementation() == null) continue;
                for (var instruction : method.getImplementation().getInstructions()) {
                    if (!(instruction instanceof ReferenceInstruction indexed)
                            || !(indexed.getReference() instanceof MethodReference target)) continue;
                    String owner = target.getDefiningClass();
                    if (!replaced(owner)) continue;
                    if (!after.containsKey(owner)) throw new IllegalStateException("Missing target: " + owner);
                    String descriptor = ReferenceUtil.getMethodDescriptor(target);
                    Set<String> previous = oldMethods.computeIfAbsent(owner, name -> methodDescriptors(before.get(name)));
                    if (previous.contains(descriptor) &&
                            !newMethods.computeIfAbsent(owner, name -> methodDescriptors(after.get(name))).contains(descriptor)) {
                        throw new IllegalStateException("Broken caller: " + descriptor);
                    }
                    calls++;
                }
            }
        }
        System.out.printf("Verified %d DEX classes and %d calls to updated code.%n", after.size(), calls);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("filter|verify BASE OUTPUT");
        Path base = Path.of(args[1]);
        Path output = Path.of(args[2]);
        if (args[0].equals("filter")) filter(base, output);
        else if (args[0].equals("verify")) verify(base, output);
        else throw new IllegalArgumentException(args[0]);
    }
}
