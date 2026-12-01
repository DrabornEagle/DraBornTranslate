// SPDX-License-Identifier: AGPL-3.0-only
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.builder.MutableMethodImplementation;
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.writer.io.FileDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

final class PortalDelta {
    private static final String APP = "Lcom/draborneagle/draborntranslate/";
    private static final String HOME = APP + "HomeActivity;";
    private static final String CAMERA = APP + "camera/";
    private static final String ENTRY = CAMERA + "CameraEntry;";
    private static final MethodReference ADD_ENTRY = new ImmutableMethodReference(
        ENTRY, "add", List.of("Landroid/app/Activity;", "Landroid/widget/LinearLayout;"), "V");

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Usage: PortalDelta <baseline dex dir> <camera dex dir> <output dir>");
        List<File> baseline = dexes(Path.of(args[0]));
        List<File> compiled = dexes(Path.of(args[1]));
        Path destination = Path.of(args[2]);
        Files.createDirectories(destination);
        Map<String, ClassDef> oldClasses = classes(baseline);
        Map<String, ClassDef> newClasses = classes(compiled);
        if (!oldClasses.containsKey(HOME) || !newClasses.containsKey(ENTRY) ||
                !newClasses.containsKey(CAMERA + "PortalCameraActivity;")) {
            throw new IllegalArgumentException("The baseline home screen or the camera feature is missing");
        }

        int index = 1;
        for (File dex : baseline) {
            var original = DexFileFactory.loadDexFile(dex, null);
            var selected = new ArrayList<ClassDef>();
            for (ClassDef type : original.getClasses()) {
                String name = type.getType();
                if (!newClasses.containsKey(name) || preserve(name)) {
                    selected.add(name.equals(HOME) ? addCameraEntry(type) : type);
                }
            }
            if (selected.isEmpty()) continue;
            var output = outputDex(destination, index++);
            if (selected.size() == original.getClasses().size() && selected.stream().noneMatch(type -> type.getType().equals(HOME))) {
                Files.copy(dex.toPath(), output);
            } else {
                write(output, new DexPool(original.getOpcodes()), selected);
            }
        }
        for (File dex : compiled) {
            var original = DexFileFactory.loadDexFile(dex, null);
            var selected = new ArrayList<ClassDef>();
            for (ClassDef type : original.getClasses()) {
                String name = type.getType();
                if (!preserve(name) || !oldClasses.containsKey(name) && !name.startsWith(APP)) selected.add(type);
            }
            if (!selected.isEmpty()) write(outputDex(destination, index++), new DexPool(original.getOpcodes()), selected);
        }

        var result = classes(dexes(destination));
        for (var type : oldClasses.entrySet()) {
            if (!result.containsKey(type.getKey())) {
                throw new IllegalStateException("Missing baseline class: " + type.getKey());
            }
        }
        assertCameraLinks(newClasses, result);
        System.out.println("Preserved the released app classes and linked the camera feature (" + result.size() + " classes).");
    }

    private static boolean preserve(String type) {
        return (type.startsWith(APP) && !type.startsWith(CAMERA)
                && !type.startsWith(APP + "R$") && !type.equals(APP + "R;")
                && !type.equals(APP + "GameTranslationPipelineKt;")
                && !type.equals(APP + "GameTranslatorEngine;")
                && !type.startsWith(APP + "GameTranslatorEngine$"))
            || type.startsWith("Lcom/gametranslator/gametranslator_mobile/")
            || type.startsWith("Lcom/draborneagle/draborn_console/");
    }

    private static List<File> dexes(Path dir) throws Exception {
        try (var paths = Files.list(dir)) {
            return paths.filter(path -> path.getFileName().toString().matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex"))
                .sorted().map(Path::toFile).toList();
        }
    }

    private static Map<String, ClassDef> classes(List<File> files) throws Exception {
        var classes = new LinkedHashMap<String, ClassDef>();
        for (File file : files) {
            for (ClassDef type : DexFileFactory.loadDexFile(file, null).getClasses()) {
                if (classes.put(type.getType(), type) != null) {
                    throw new IllegalArgumentException("Duplicate class " + type.getType() + " in " + file);
                }
            }
        }
        if (classes.isEmpty()) throw new IllegalArgumentException("No DEX classes");
        return classes;
    }

    private static Path outputDex(Path directory, int index) {
        return directory.resolve(index == 1 ? "classes.dex" : "classes" + index + ".dex");
    }

    private static void write(Path output, DexPool pool, List<ClassDef> types) throws Exception {
        for (ClassDef type : types) pool.internClass(type);
        var file = new FileDataStore(output.toFile());
        try {
            pool.writeTo(file);
        } finally {
            file.close();
        }
    }

    private static ClassDef addCameraEntry(ClassDef home) {
        var methods = new ArrayList<Method>();
        boolean added = false;
        for (Method method : home.getMethods()) {
            if (method.getName().equals("onCreate") && method.getParameterTypes().equals(List.of("Landroid/os/Bundle;"))) {
                methods.add(withEntry(method));
                added = true;
            } else methods.add(method);
        }
        if (!added) throw new IllegalArgumentException("The baseline home screen has no onCreate method");
        return new ImmutableClassDef(home.getType(), home.getAccessFlags(), home.getSuperclass(), home.getInterfaces(),
            home.getSourceFile(), home.getAnnotations(), home.getFields(), methods);
    }

    private static Method withEntry(Method method) {
        var body = new MutableMethodImplementation(method.getImplementation());
        int activity = body.getRegisterCount() - 2;
        int missionTitle = -1;
        var instructions = body.getInstructions();
        for (int i = 0; i < instructions.size(); i++) {
            var instruction = instructions.get(i);
            if (!(instruction instanceof ReferenceInstruction ref)) continue;
            if (ref.getReference() instanceof StringReference str && str.getString().equals("Görev Ara/Oku")) {
                missionTitle = i;
            }
            if (missionTitle >= 0 && i - missionTitle <= 12 && instruction instanceof BuilderInstruction35c invoke
                    && ref.getReference() instanceof MethodReference call && call.getDefiningClass().equals(APP + "AppScreensKt;")
                    && call.getName().equals("addBelow") && invoke.getRegisterCount() == 3) {
                body.addInstruction(i + 1, new BuilderInstruction35c(
                    Opcode.INVOKE_STATIC, 2, activity, invoke.getRegisterC(), 0, 0, 0, ADD_ENTRY));
                return new ImmutableMethod(method.getDefiningClass(), method.getName(), method.getParameters(),
                    method.getReturnType(), method.getAccessFlags(), method.getAnnotations(), method.getHiddenApiRestrictions(), body);
            }
        }
        throw new IllegalArgumentException("Could not locate the mission tile in the released home screen");
    }

    private static void assertCameraLinks(Map<String, ClassDef> compiled, Map<String, ClassDef> result) {
        for (ClassDef type : compiled.values()) {
            if (preserve(type.getType()) || !type.getType().startsWith(APP)) continue;
            for (Method method : type.getMethods()) {
                if (method.getImplementation() == null) continue;
                for (var instruction : method.getImplementation().getInstructions()) {
                    if (!(instruction instanceof ReferenceInstruction ref) || !(ref.getReference() instanceof MethodReference target)
                            || !target.getDefiningClass().startsWith(APP) || !preserve(target.getDefiningClass())) continue;
                    ClassDef recipient = result.get(target.getDefiningClass());
                    if (recipient == null || !hasMethod(recipient, target, result)) {
                        throw new IllegalStateException("Camera integration cannot call " + target + " from " + method);
                    }
                }
            }
        }
    }

    private static boolean hasMethod(ClassDef type, MethodReference target, Map<String, ClassDef> result) {
        for (Method candidate : type.getMethods()) {
            if (candidate.getName().equals(target.getName()) && candidate.getReturnType().equals(target.getReturnType())
                    && candidate.getParameterTypes().equals(target.getParameterTypes())) return true;
        }
        ClassDef parent = result.get(type.getSuperclass());
        if (parent != null && hasMethod(parent, target, result)) return true;
        for (String name : type.getInterfaces()) {
            ClassDef iface = result.get(name);
            if (iface != null && hasMethod(iface, target, result)) return true;
        }
        return false;
    }
}
