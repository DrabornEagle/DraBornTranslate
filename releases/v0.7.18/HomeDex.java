// SPDX-License-Identifier: AGPL-3.0-only
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.builder.BuilderInstruction;
import org.jf.dexlib2.builder.MutableMethodImplementation;
import org.jf.dexlib2.builder.instruction.BuilderInstruction35c;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.writer.io.FileDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

final class HomeDex {
    private static final String HOME = "Lcom/draborneagle/draborntranslate/HomeActivity;";
    private static final MethodReference ENTRY = new ImmutableMethodReference(
        "Lcom/draborneagle/draborntranslate/liveaudio/LiveAudioEntry;", "add",
        List.of("Landroid/app/Activity;", "Landroid/widget/LinearLayout;"), "V");

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: HomeDex <old dex> <new dex>");
        var original = DexFileFactory.loadDexFile(new File(args[0]), null);
        ClassDef launcher = original.getClasses().stream().filter(type -> type.getType().equals(HOME)).findFirst().orElse(null);
        if (launcher == null) return;
        var updated = new DexPool(original.getOpcodes());
        for (ClassDef type : original.getClasses()) updated.internClass(type.getType().equals(HOME) ? home(type) : type);
        updated.writeTo(new FileDataStore(new File(args[1])));
    }

    private static ClassDef home(ClassDef type) {
        List<Method> methods = new ArrayList<>();
        boolean installed = false;
        for (Method current : type.getMethods()) {
            if (current.getName().equals("onCreate") && current.getParameterTypes().equals(List.of("Landroid/os/Bundle;"))) {
                methods.add(addEntry(current));
                installed = true;
            } else methods.add(current);
        }
        if (!installed) throw new IllegalArgumentException("Launcher onCreate not found");
        return new ImmutableClassDef(type.getType(), type.getAccessFlags(), type.getSuperclass(), type.getInterfaces(),
            type.getSourceFile(), type.getAnnotations(), type.getFields(), methods);
    }

    private static Method addEntry(Method current) {
        var body = new MutableMethodImplementation(current.getImplementation());
        int thisRegister = body.getRegisterCount() - 2;
        List<BuilderInstruction> instructions = body.getInstructions();
        for (int i = 0; i < instructions.size(); i++) {
            if (!(instructions.get(i) instanceof ReferenceInstruction ref) ||
                !(ref.getReference() instanceof MethodReference call) || !call.getName().equals("homeCover")) continue;
            for (int j = i + 1; j < Math.min(i + 5, instructions.size()); j++) {
                if (!(instructions.get(j) instanceof BuilderInstruction35c invoke) ||
                    !(invoke.getReference() instanceof MethodReference add) || !add.getName().equals("addView") ||
                    !add.getDefiningClass().equals("Landroid/widget/LinearLayout;") || invoke.getRegisterCount() != 2) continue;
                body.addInstruction(j + 1, new BuilderInstruction35c(Opcode.INVOKE_STATIC, 2,
                    thisRegister, invoke.getRegisterC(), 0, 0, 0, ENTRY));
                return new ImmutableMethod(current.getDefiningClass(), current.getName(), current.getParameters(),
                    current.getReturnType(), current.getAccessFlags(), current.getAnnotations(), current.getHiddenApiRestrictions(), body);
            }
        }
        throw new IllegalArgumentException("Launcher cover insertion point not found");
    }
}
