/*
 * Copyright (c) 2008, 2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives the user the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.core.v1.compiler;

import javax.tools.*;
import java.io.File;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;

public class CompilerUtil {
    protected static final File DESTINATION_DIRECTORY = new File("build/test-recompiled");
    protected static final String DESTINATION_DIRECTORY_PATH = DESTINATION_DIRECTORY.getAbsolutePath();

    public static boolean compile(String preferredJavaVersion, JavaFileObject... javaFileObjects) throws Exception {
        boolean compilationSuccess = false;
        String javaVersion = getJavaVersion(preferredJavaVersion);

        DESTINATION_DIRECTORY.mkdirs();

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StringWriter writer = new StringWriter();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> options = Arrays.asList("-source", javaVersion, "-target", javaVersion, "-d", DESTINATION_DIRECTORY_PATH, "-cp", System.getProperty("java.class.path"));
        List<JavaFileObject> compilationUnits = Arrays.asList(javaFileObjects);

        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            compilationSuccess = compiler.getTask(writer, fileManager, diagnostics, options, null, compilationUnits).call();

            if (!diagnostics.getDiagnostics().isEmpty()) {
                StringBuilder sb = new StringBuilder();

                for (Diagnostic d : diagnostics.getDiagnostics()) {
                    switch (d.getKind()) {
                        case NOTE:
                        case WARNING:
                            break;
                        default:
                            if (d.getLineNumber() > 0) {
                                sb.append(String.format("%-7s - line %-4d- %s%n", d.getKind(), d.getLineNumber(), d.getMessage(null)));
                            } else {
                                sb.append(String.format("%-7s -          - %s%n", d.getKind(), d.getMessage(null)));
                            }
                            break;
                    }
                }

                if (sb.length() > 0) {
                    System.err.println(compilationUnits.get(0).getName());
                    System.err.print(sb.toString());
                }
            }
        }

        return compilationSuccess;
    }

    private static String getJavaVersion(String preferredJavaVersion) {
        int numericSystemJavaVersion = parseJavaVersion(System.getProperty("java.version"));

        if (numericSystemJavaVersion <= 8) {
            return preferredJavaVersion;
        }

        int numericPreferredJavaVersion = Math.max(parseJavaVersion(preferredJavaVersion), 6);
        int numericMinimumJavaVersion = getMinimumJavaVersion(numericSystemJavaVersion);

        if (numericPreferredJavaVersion >= numericMinimumJavaVersion) {
            return (numericPreferredJavaVersion == 6) ? "1.6" : preferredJavaVersion;
        }

        // The javac of the running JDK cannot target older releases anymore: '-source 6' was removed
        // in JDK 12 and '-source 7' in JDK 20. Recompile with the oldest release supported by the
        // running JDK instead of letting the compiler reject the options.
        return Integer.toString(numericMinimumJavaVersion);
    }

    /** Returns the oldest release the javac of the running JDK can target */
    private static int getMinimumJavaVersion(int numericSystemJavaVersion) {
        if (numericSystemJavaVersion >= 20) {
            // JDK 20 removed the support of '-source 7' / '-target 7'
            return 8;
        } else if (numericSystemJavaVersion >= 12) {
            // JDK 12 removed the support of '-source 6' / '-target 6'
            return 7;
        }

        return 6;
    }

    private static int parseJavaVersion(String javaVersion) {
        if(javaVersion.startsWith("1.")) {
            javaVersion = javaVersion.substring(2, 3);
        } else {
            int index = javaVersion.indexOf(".");

            if(index != -1) {
                javaVersion = javaVersion.substring(0, index);
            }
        }

        return Integer.parseInt(javaVersion);
    }
}
