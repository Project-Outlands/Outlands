package coremodtest;

import net.minecraft.launchwrapper.IClassTransformer;

/**
 * Stands in for a coremod's transformer: it records what it was asked and answers what the test told it to.
 *
 * <p>It is deliberately not in a {@code net.minecraftforge} package. The class loader loads everything under
 * {@code net.minecraft} itself, and that prefix covers {@code net.minecraftforge} as well, so a loader with no class
 * path of its own could not find a transformer that lived there.
 */
public class RecordingTransformer implements IClassTransformer {

    public static final int PRIORITY = 42;

    public static String name;
    public static String transformedName;
    public static byte[] basicClass;
    public static byte[] answer;
    public static RuntimeException failure;

    public static void reset() {
        name = null;
        transformedName = null;
        basicClass = null;
        answer = null;
        failure = null;
    }

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        RecordingTransformer.name = name;
        RecordingTransformer.transformedName = transformedName;
        RecordingTransformer.basicClass = basicClass;
        if (failure != null) {
            throw failure;
        }
        return answer;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }
}
