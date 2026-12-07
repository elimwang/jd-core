# JD-Core

JD-Core is a JAVA decompiler written in JAVA.

- Java Decompiler project home page:
[http://java-decompiler.github.io](https://java-decompiler.github.io)
- JD-Core source code:
[https://github.com/java-decompiler/jd-core](https://github.com/java-decompiler/jd-core)
- JCenter Maven repository:
[https://jcenter.bintray.com/](https://bintray.com/java-decompiler/maven/org.jd%3Ajd-core/_latestVersion)

## Description
JD-Core is a standalone JAVA library containing the JAVA decompiler of
"Java Decompiler project". It supports class files from Java 1.1 up to Java 25,
including Lambda expressions, method references, default methods, module declarations
(Java 9), `invokedynamic` string concatenation (Java 9), switch expressions (Java 14),
`instanceof` patterns (Java 16) and pattern matching for `switch` (Java 21).
JD-Core is the engine of JD-GUI.

Switch expressions have no dedicated byte code: `javac` pushes the value of each branch and
jumps to a common block. JD-Core stores the value of every branch in a synthetic local variable,
so the generated source is the equivalent `switch` statement followed by a `return`/assignment
of that variable (not the `switch (...) { case 1 -> ... }` form).

Pattern matching for `switch` (Java 21, `java.lang.runtime.SwitchBootstraps`) is expanded: the
`typeSwitch` / `enumSwitch` call sites are decoded back to a chain of `instanceof` (resp. `==`)
tests, and the branches keep their value:

```java
// case null -> "null"; case String s -> "s:" + s; default -> "other";
if (object == null) {
    return "null";
} else if (object instanceof String) {
    s = (String)object;
    return "s:" + s;
} else {
    return "other";
}
```

Known limitations: records (Java 16) are decompiled as their desugared form, `permits` clauses are
ignored, and a `switch` branch protected by a guard (`case String s when s.isEmpty()`) is displayed
as a byte code listing: `javac` then compiles the matching as a loop which restarts the
`typeSwitch` call, and the resulting control flow graph cannot be mapped back to a pattern.

Nested `switch` declarations are mapped back to their source form, including a `default` branch
which ends with a `break` and shares its successor with the other branches:

```java
switch (a) {
  case 1:
    switch (b) { case 2: r = 20; break; default: r = 21; }
    break;
  default:
    r = a + b;
}
```

## How to build JD-Core ?
A JDK **8 or more** is required, the Gradle wrapper downloads Gradle 8.10.2 automatically:
```
> git clone https://github.com/java-decompiler/jd-core.git
> cd jd-core
> ./gradlew build
```
generate _"build/libs/jd-core-x.y.z.jar"_, published to the local Maven repository with
`./gradlew publishToMavenLocal` (jcenter/bintray no longer exist).

## How to use JD-Core ?

1. Implement the
_[org.jd.core.loader.Loader](https://github.com/java-decompiler/jd-core/blob/master/src/main/java/org/jd/core/v1/api/loader/Loader.java)_
interface,
2. Implement the
_[org.jd.core.printer.Printer](https://github.com/java-decompiler/jd-core/blob/master/src/main/java/org/jd/core/v1/api/printer/Printer.java)_
interface,
3. And call the method _"decompile(loader, printer, internalTypeName);"_

## Example

1. Implement the _Loader_ interface:
```java
Loader loader = new Loader() {
    @Override
    public byte[] load(String internalName) throws LoaderException {
        InputStream is = this.getClass().getResourceAsStream("/" + internalName + ".class");

        if (is == null) {
            return null;
        } else {
            try (InputStream in=is; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int read = in.read(buffer);

                while (read > 0) {
                    out.write(buffer, 0, read);
                    read = in.read(buffer);
                }

                return out.toByteArray();
            } catch (IOException e) {
                throw new LoaderException(e);
            }
        }
    }

    @Override
    public boolean canLoad(String internalName) {
        return this.getClass().getResource("/" + internalName + ".class") != null;
    }
};
```

2. Implement the _Printer_ interface
```java
Printer printer = new Printer() {
    protected static final String TAB = "  ";
    protected static final String NEWLINE = "\n";

    protected int indentationCount = 0;
    protected StringBuilder sb = new StringBuilder();

    @Override public String toString() { return sb.toString(); }

    @Override public void start(int maxLineNumber, int majorVersion, int minorVersion) {}
    @Override public void end() {}

    @Override public void printText(String text) { sb.append(text); }
    @Override public void printNumericConstant(String constant) { sb.append(constant); }
    @Override public void printStringConstant(String constant, String ownerInternalName) { sb.append(constant); }
    @Override public void printKeyword(String keyword) { sb.append(keyword); }
    @Override public void printDeclaration(int type, String internalTypeName, String name, String descriptor) { sb.append(name); }
    @Override public void printReference(int type, String internalTypeName, String name, String descriptor, String ownerInternalName) { sb.append(name); }

    @Override public void indent() { this.indentationCount++; }
    @Override public void unindent() { this.indentationCount--; }

    @Override public void startLine(int lineNumber) { for (int i=0; i<indentationCount; i++) sb.append(TAB); }
    @Override public void endLine() { sb.append(NEWLINE); }
    @Override public void extraLine(int count) { while (count-- > 0) sb.append(NEWLINE); }

    @Override public void startMarker(int type) {}
    @Override public void endMarker(int type) {}
};
```

3. And call the method _"decompile(loader, printer, internalTypeName);"_
```java
ClassFileToJavaSourceDecompiler decompiler = new ClassFileToJavaSourceDecompiler();

decompiler.decompile(loader, printer, "path/to/YourClass");

String source = printer.toString();
```

## License
Released under the [GNU GPL v3](LICENSE).
