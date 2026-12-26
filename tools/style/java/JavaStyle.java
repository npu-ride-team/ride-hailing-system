import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

/** Adds control-flow braces using the JDK parser and checks literal preservation. */
public final class JavaStyle {
    private static final List<String> SOURCE_ROOTS = List.of("backend/src", "services/payment/src",
        "services/pricing/src", "deploy/d-services/distributed/src", "tools/style/java");

    private JavaStyle() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                "Usage: JavaStyle.java <braces|snapshot|verify> <repository> [manifest]");
        }
        String mode = args[0];
        Path root = Path.of(args[1]).toAbsolutePath().normalize();
        List<Path> files = sourceFiles(root);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("Java style tools require a full JDK 21 or newer.");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask)compiler.getTask(null, manager, diagnostics,
                List.of("-proc:none", "--release", "21"), null, manager.getJavaFileObjectsFromPaths(files));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            for (var diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    throw new IllegalStateException(diagnostic.toString());
                }
            }
            if (mode.equals("braces")) {
                int changed = 0;
                SourcePositions positions = Trees.instance(task).getSourcePositions();
                for (CompilationUnitTree unit : units) {
                    changed += addBraces(unit, positions) ? 1 : 0;
                }
                System.out.println("Added control-flow braces in " + changed + " of " + files.size() + " Java files.");
            } else if (mode.equals("snapshot") || mode.equals("verify")) {
                Path manifest = Path.of(args[2]);
                Map<String, List<String>> values = literals(root, units);
                if (mode.equals("snapshot")) {
                    writeManifest(manifest, values);
                    System.out.println("Recorded literal values for " + values.size() + " Java files.");
                } else {
                    Map<String, List<String>> previous = readManifest(manifest);
                    for (var entry : previous.entrySet()) {
                        if (!entry.getValue().equals(values.get(entry.getKey()))) {
                            throw new IllegalStateException("Java literal values changed: " + entry.getKey());
                        }
                    }
                    System.out.println("Verified unchanged literal values in " + previous.size() + " Java files.");
                }
            } else {
                throw new IllegalArgumentException("Unknown operation: " + mode);
            }
        }
    }

    private static List<Path> sourceFiles(Path root) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String sourceRoot : SOURCE_ROOTS) {
            Path directory = root.resolve(sourceRoot);
            if (Files.isDirectory(directory)) {
                try (var paths = Files.walk(directory)) {
                    paths.filter(path -> path.toString().endsWith(".java")).sorted().forEach(files::add);
                }
            }
        }
        return files;
    }

    private static boolean addBraces(CompilationUnitTree unit, SourcePositions positions) throws IOException {
        Map<Integer, StringBuilder> insertions = new TreeMap<>(Comparator.reverseOrder());
        new TreeScanner<Void, Void>() {
            private void wrap(StatementTree statement) {
                if (statement instanceof BlockTree) {
                    return;
                }
                int start = Math.toIntExact(positions.getStartPosition(unit, statement));
                int end = Math.toIntExact(positions.getEndPosition(unit, statement));
                if (start < 0 || end <= start) {
                    throw new IllegalStateException("Missing statement positions in " + unit.getSourceFile().getName());
                }
                insertions.computeIfAbsent(start, key -> new StringBuilder()).append("{\n");
                insertions.computeIfAbsent(end, key -> new StringBuilder()).append("\n}");
            }

            @Override
            public Void visitIf(IfTree tree, Void unused) {
                wrap(tree.getThenStatement());
                StatementTree otherwise = tree.getElseStatement();
                if (otherwise != null && !(otherwise instanceof IfTree)) {
                    wrap(otherwise);
                }
                return super.visitIf(tree, unused);
            }

            @Override
            public Void visitForLoop(ForLoopTree tree, Void unused) {
                wrap(tree.getStatement());
                return super.visitForLoop(tree, unused);
            }

            @Override
            public Void visitEnhancedForLoop(EnhancedForLoopTree tree, Void unused) {
                wrap(tree.getStatement());
                return super.visitEnhancedForLoop(tree, unused);
            }

            @Override
            public Void visitWhileLoop(WhileLoopTree tree, Void unused) {
                wrap(tree.getStatement());
                return super.visitWhileLoop(tree, unused);
            }

            @Override
            public Void visitDoWhileLoop(DoWhileLoopTree tree, Void unused) {
                wrap(tree.getStatement());
                return super.visitDoWhileLoop(tree, unused);
            }
        }.scan(unit, null);
        if (insertions.isEmpty()) {
            return false;
        }
        Path file = Path.of(unit.getSourceFile().toUri());
        StringBuilder source = new StringBuilder(Files.readString(file));
        insertions.forEach(source::insert);
        Files.writeString(file, source);
        return true;
    }

    private static Map<String, List<String>> literals(Path root, List<CompilationUnitTree> units) {
        Map<String, List<String>> result = new TreeMap<>();
        for (CompilationUnitTree unit : units) {
            List<String> values = new ArrayList<>();
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitLiteral(LiteralTree tree, Void unused) {
                    values.add(tree.getKind().name() + ":" + tree.getValue());
                    return super.visitLiteral(tree, unused);
                }
            }.scan(unit, null);
            result.put(root.relativize(Path.of(unit.getSourceFile().toUri())).toString().replace('\\', '/'), values);
        }
        return result;
    }

    private static void writeManifest(Path manifest, Map<String, List<String>> values) throws IOException {
        try (var output = new DataOutputStream(Files.newOutputStream(manifest))) {
            output.writeInt(values.size());
            for (var entry : values.entrySet()) {
                output.writeUTF(entry.getKey());
                output.writeInt(entry.getValue().size());
                for (String value : entry.getValue()) {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    output.writeInt(bytes.length);
                    output.write(bytes);
                }
            }
        }
    }

    private static Map<String, List<String>> readManifest(Path manifest) throws IOException {
        Map<String, List<String>> values = new TreeMap<>();
        try (var input = new DataInputStream(Files.newInputStream(manifest))) {
            int files = input.readInt();
            for (int file = 0; file < files; file++) {
                String name = input.readUTF();
                int count = input.readInt();
                List<String> literals = new ArrayList<>();
                for (int literal = 0; literal < count; literal++) {
                    literals.add(new String(input.readNBytes(input.readInt()), StandardCharsets.UTF_8));
                }
                values.put(name, literals);
            }
        }
        return values;
    }
}
