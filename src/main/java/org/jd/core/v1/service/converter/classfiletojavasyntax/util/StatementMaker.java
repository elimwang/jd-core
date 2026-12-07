/*
 * Copyright (c) 2008, 2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives the user the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.core.v1.service.converter.classfiletojavasyntax.util;

import org.jd.core.v1.model.classfile.ClassFile;
import org.jd.core.v1.model.classfile.Constants;
import org.jd.core.v1.model.classfile.attribute.AttributeCode;
import org.jd.core.v1.model.javasyntax.AbstractJavaSyntaxVisitor;
import org.jd.core.v1.model.javasyntax.declaration.FieldDeclarator;
import org.jd.core.v1.model.javasyntax.declaration.MethodDeclaration;
import org.jd.core.v1.model.javasyntax.expression.*;
import org.jd.core.v1.model.javasyntax.statement.*;
import org.jd.core.v1.model.javasyntax.type.BaseType;
import org.jd.core.v1.model.javasyntax.type.ObjectType;
import org.jd.core.v1.model.javasyntax.type.PrimitiveType;
import org.jd.core.v1.model.javasyntax.type.Type;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.cfg.BasicBlock;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.cfg.ControlFlowGraph;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.declaration.ClassFileBodyDeclaration;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.declaration.ClassFileConstructorOrMethodDeclaration;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.declaration.ClassFileFieldDeclaration;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.expression.ClassFileLocalVariableReferenceExpression;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.expression.ClassFileSwitchBootstrapsExpression;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.statement.ClassFileBreakContinueStatement;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.statement.ClassFileTryStatement;
import org.jd.core.v1.service.converter.classfiletojavasyntax.model.localvariable.AbstractLocalVariable;
import org.jd.core.v1.service.converter.classfiletojavasyntax.visitor.*;
import org.jd.core.v1.util.DefaultList;
import org.jd.core.v1.util.DefaultStack;

import java.util.*;

import static org.jd.core.v1.model.javasyntax.expression.Expression.UNKNOWN_LINE_NUMBER;
import static org.jd.core.v1.model.javasyntax.expression.NoExpression.NO_EXPRESSION;
import static org.jd.core.v1.model.javasyntax.type.ObjectType.TYPE_UNDEFINED_OBJECT;
import static org.jd.core.v1.model.javasyntax.type.PrimitiveType.*;
import static org.jd.core.v1.service.converter.classfiletojavasyntax.model.cfg.BasicBlock.*;

public class StatementMaker {
    protected static final SwitchCaseComparator SWITCH_CASE_COMPARATOR = new SwitchCaseComparator();
    protected static final NullExpression FINALLY_EXCEPTION_EXPRESSION = new NullExpression(new ObjectType("java/lang/Exception", "java.lang.Exception", "Exception"));
    protected static final MergeTryWithResourcesStatementVisitor MERGE_TRY_WITH_RESOURCES_STATEMENT_VISITOR = new MergeTryWithResourcesStatementVisitor();

    protected TypeMaker typeMaker;
    protected Map<String, BaseType> typeBounds;
    protected LocalVariableMaker localVariableMaker;
    protected ByteCodeParser byteCodeParser;
    protected int majorVersion;
    protected String internalTypeName;
    protected ClassFileBodyDeclaration bodyDeclaration;
    protected Type returnedType;
    protected DefaultStack<Expression> stack = new DefaultStack<>();
    protected RemoveFinallyStatementsVisitor removeFinallyStatementsVisitor;
    protected RemoveBinaryOpReturnStatementsVisitor removeBinaryOpReturnStatementsVisitor;
    protected UpdateIntegerConstantTypeVisitor updateIntegerConstantTypeVisitor;
    protected SearchFirstLineNumberVisitor searchFirstLineNumberVisitor = new SearchFirstLineNumberVisitor();
    protected MemberVisitor memberVisitor = new MemberVisitor();
    protected boolean removeFinallyStatementsFlag = false;
    protected boolean mergeTryWithResourcesStatementFlag = false;
    // Number of synthetic local variables created to rebuild Java 14+ switch expressions
    protected int switchVariableCount = 0;

    public StatementMaker(TypeMaker typeMaker, LocalVariableMaker localVariableMaker, ClassFileConstructorOrMethodDeclaration comd) {
        ClassFile classFile = comd.getClassFile();

        this.typeMaker = typeMaker;
        this.typeBounds = comd.getTypeBounds();
        this.localVariableMaker = localVariableMaker;
        this.majorVersion = classFile.getMajorVersion();
        this.internalTypeName = classFile.getInternalTypeName();
        this.bodyDeclaration = comd.getBodyDeclaration();
        this.returnedType = comd.getReturnedType();
        this.byteCodeParser = new ByteCodeParser(typeMaker, localVariableMaker, classFile, this.bodyDeclaration, comd);
        this.removeFinallyStatementsVisitor = new RemoveFinallyStatementsVisitor(localVariableMaker);
        this.removeBinaryOpReturnStatementsVisitor = new RemoveBinaryOpReturnStatementsVisitor(localVariableMaker);
        this.updateIntegerConstantTypeVisitor = new UpdateIntegerConstantTypeVisitor(comd.getReturnedType());
    }

    public Statements make(ControlFlowGraph cfg) {
        Statements statements = new Statements();
        Statements jumps = new Statements();
        WatchDog watchdog = new WatchDog();

        localVariableMaker.pushFrame(statements);

        // Generate statements
        makeStatements(watchdog, cfg.getStart(), statements, jumps);

        // Remove 'finally' statements
        if (removeFinallyStatementsFlag) {
            removeFinallyStatementsVisitor.init();
            statements.accept(removeFinallyStatementsVisitor);
        }

        // Merge 'try-with-resources' statements
        if (mergeTryWithResourcesStatementFlag) {
            statements.accept(MERGE_TRY_WITH_RESOURCES_STATEMENT_VISITOR);
        }

        // Replace pattern "synthetic_local_var = ...; return synthetic_local_var;" with "return ...;"
        statements.accept(removeBinaryOpReturnStatementsVisitor);

        // Remove last 'return' statement
        if (!statements.isEmpty() && statements.getLast().isReturnStatement()) {
            statements.removeLast();
        }

        localVariableMaker.popFrame();

        // Update integer constant type to 'byte', 'char', 'short' or 'int'
        statements.accept(updateIntegerConstantTypeVisitor);

        // Change ++i; with i++;
        replacePreOperatorWithPostOperator(statements);

        if (!jumps.isEmpty()) {
            updateJumpStatements(jumps);
        }

        return statements;
    }

    /**
     * A recursive, next neighbour first, statements builder from basic blocks.
     *
     * @param basicBlock Current basic block
     * @param statements List to populate
     */
    @SuppressWarnings("unchecked")
    protected int dbgBlock = -1;
    protected int dbgStack = -1;

    protected void makeStatements(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        dbgBlock = basicBlock.getIndex();
        dbgStack = stack.size();
        Statements subStatements, elseStatements;
        Expression condition, exp1, exp2;

        switch (basicBlock.getType()) {
            case TYPE_START:
                watchdog.check(basicBlock, basicBlock.getNext());
                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                break;
            case TYPE_END:
                break;
            case TYPE_STATEMENTS:
                watchdog.check(basicBlock, basicBlock.getNext());
            case TYPE_THROW:
                parseByteCode(basicBlock, statements);
                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                break;
            case TYPE_RETURN:
                statements.add(ReturnStatement.RETURN);
                break;
            case TYPE_RETURN_VALUE:
            case TYPE_GOTO_IN_TERNARY_OPERATOR:
                parseByteCode(basicBlock, statements);
                break;
            case TYPE_SWITCH:
                parseSwitch(watchdog, basicBlock, statements, jumps);
                break;
            case TYPE_SWITCH_BREAK:
                statements.add(BreakStatement.BREAK);
                break;
            case TYPE_TRY:
                parseTry(watchdog, basicBlock, statements, jumps, false, false);
                break;
            case TYPE_TRY_JSR:
                parseTry(watchdog, basicBlock, statements, jumps, true, false);
                break;
            case TYPE_TRY_ECLIPSE:
                parseTry(watchdog, basicBlock, statements, jumps, false, true);
                break;
            case TYPE_JSR:
                parseJSR(watchdog, basicBlock, statements, jumps);
                break;
            case TYPE_RET:
                parseByteCode(basicBlock, statements);
                break;
            case TYPE_IF:
                parseIf(watchdog, basicBlock, statements, jumps);
                break;
            case TYPE_IF_ELSE:
                watchdog.check(basicBlock, basicBlock.getCondition());
                makeStatements(watchdog, basicBlock.getCondition(), statements, jumps);
                condition = stack.pop();
                DefaultStack<Expression> backup = new DefaultStack<>(stack);
                watchdog.check(basicBlock, basicBlock.getSub1());
                subStatements = makeSubStatements(watchdog, basicBlock.getSub1(), statements, jumps);
                if (!basicBlock.getSub2().matchType(TYPE_LOOP_END|TYPE_LOOP_CONTINUE|TYPE_LOOP_START) && (stack.size() != backup.size())) {
                    stack.copy(backup);
                }
                watchdog.check(basicBlock, basicBlock.getSub2());
                elseStatements = makeSubStatements(watchdog, basicBlock.getSub2(), statements, jumps);
                statements.add(new IfElseStatement(condition, subStatements, elseStatements));
                watchdog.check(basicBlock, basicBlock.getNext());
                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                break;
            case TYPE_CONDITION:
                if (basicBlock.getSub1() != END) {
                    stack.push(makeExpression(watchdog, basicBlock.getSub1(), statements, jumps));
                }
                if (basicBlock.getSub2() != END) {
                    stack.push(makeExpression(watchdog, basicBlock.getSub2(), statements, jumps));
                }
                parseByteCode(basicBlock, statements);
                break;
            case TYPE_CONDITION_OR:
                watchdog.check(basicBlock, basicBlock.getSub1());
                exp1 = makeExpression(watchdog, basicBlock.getSub1(), statements, jumps);
                watchdog.check(basicBlock, basicBlock.getSub2());
                exp2 = makeExpression(watchdog, basicBlock.getSub2(), statements, jumps);
                stack.push(new BinaryOperatorExpression(basicBlock.getFirstLineNumber(), PrimitiveType.TYPE_BOOLEAN, exp1, "||", exp2, 14));
                break;
            case TYPE_CONDITION_AND:
                watchdog.check(basicBlock, basicBlock.getSub1());
                exp1 = makeExpression(watchdog, basicBlock.getSub1(), statements, jumps);
                watchdog.check(basicBlock, basicBlock.getSub2());
                exp2 = makeExpression(watchdog, basicBlock.getSub2(), statements, jumps);
                stack.push(new BinaryOperatorExpression(basicBlock.getFirstLineNumber(), PrimitiveType.TYPE_BOOLEAN, exp1, "&&", exp2, 13));
                break;
            case TYPE_CONDITION_TERNARY_OPERATOR:
                watchdog.check(basicBlock, basicBlock.getCondition());
                makeStatements(watchdog, basicBlock.getCondition(), statements, jumps);
                condition = stack.pop();
                backup = new DefaultStack<>(stack);
                watchdog.check(basicBlock, basicBlock.getSub1());
                exp1 = makeExpression(watchdog, basicBlock.getSub1(), statements, jumps);
                if (stack.size() != backup.size()) {
                    stack.copy(backup);
                }
                watchdog.check(basicBlock, basicBlock.getSub2());
                exp2 = makeExpression(watchdog, basicBlock.getSub2(), statements, jumps);
                stack.push(parseTernaryOperator(basicBlock.getFirstLineNumber(), condition, exp1, exp2));
                parseByteCode(basicBlock, statements);
                break;
            case TYPE_TERNARY_OPERATOR:
                watchdog.check(basicBlock, basicBlock.getCondition());
                makeStatements(watchdog, basicBlock.getCondition(), statements, jumps);
                condition = stack.pop();
                backup = new DefaultStack<>(stack);
                watchdog.check(basicBlock, basicBlock.getSub1());
                exp1 = makeExpression(watchdog, basicBlock.getSub1(), statements, jumps);
                if (stack.size() != backup.size()) {
                    stack.copy(backup);
                }
                watchdog.check(basicBlock, basicBlock.getSub2());
                exp2 = makeExpression(watchdog, basicBlock.getSub2(), statements, jumps);
                stack.push(parseTernaryOperator(basicBlock.getFirstLineNumber(), condition, exp1, exp2));
                watchdog.check(basicBlock, basicBlock.getNext());
                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                break;
            case TYPE_LOOP:
                parseLoop(watchdog, basicBlock, statements, jumps);
                break;
            case TYPE_LOOP_START:
            case TYPE_LOOP_CONTINUE:
                statements.add(ContinueStatement.CONTINUE);
                break;
            case TYPE_LOOP_END:
                statements.add(BreakStatement.BREAK);
                break;
            case TYPE_JUMP:
                Statement jump = new ClassFileBreakContinueStatement(basicBlock.getFromOffset(), basicBlock.getToOffset());
                statements.add(jump);
                jumps.add(jump);
                break;
            case TYPE_INFINITE_GOTO:
                statements.add(new WhileStatement(BooleanExpression.TRUE, null));
                break;
            default:
                assert false : "Unexpected basic block: " + basicBlock.getTypeName() + ':' + basicBlock.getIndex();
                break;
        }
    }

    protected Statements makeSubStatements(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps, BasicBlock updateBasicBlock) {
        Statements subStatements = makeSubStatements(watchdog, basicBlock, statements, jumps);

        if (updateBasicBlock != null) {
            subStatements.addAll(makeSubStatements(watchdog, updateBasicBlock, statements, jumps));
        }

        return subStatements;
    }

    protected Statements makeSubStatements(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        Statements subStatements = new Statements();

        if (!statements.isEmpty() && statements.getLast().isMonitorEnterStatement()) {
            subStatements.add(statements.removeLast());
        }

        localVariableMaker.pushFrame(subStatements);
        makeStatements(watchdog, basicBlock, subStatements, jumps);
        localVariableMaker.popFrame();
        replacePreOperatorWithPostOperator(subStatements);

        if (!subStatements.isEmpty() && subStatements.getFirst().isMonitorEnterStatement()) {
            statements.add(subStatements.removeFirst());
        }

        return subStatements;
    }

    protected Expression makeExpression(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        int initialStatementCount = statements.size();

        makeStatements(watchdog, basicBlock, statements, jumps);

        if (stack.isEmpty()) {
            // Interesting... Kotlin pattern.
            // https://github.com/JetBrains/intellij-community/blob/master/platform/built-in-server/src/org/jetbrains/builtInWebServer/SingleConnectionNetService.kt
            // final override fun connectToProcess(...)
            return new StringConstantExpression("JD-Core does not support Kotlin");
        } else {
            Expression expression = stack.pop();

            if (statements.size() > initialStatementCount) {
                // Is a multi-assignment ?
                Expression boe = statements.getLast().getExpression();

                if (boe != NO_EXPRESSION) {
                    if (boe.getRightExpression() == expression) {
                        // Pattern matched -> Multi-assignment
                        statements.removeLast();
                        expression = boe;
                    } else if (expression.isNewArray()) {
                        expression = NewArrayMaker.make(statements, expression);
                    }
                }
            }

            return expression;
        }
    }

    protected void parseSwitch(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        parseByteCode(basicBlock, statements);

        List<SwitchCase> switchCases = basicBlock.getSwitchCases();
        SwitchStatement switchStatement = (SwitchStatement)statements.getLast();
        Expression condition = switchStatement.getCondition();
        Type conditionType = condition.getType();
        List<SwitchStatement.Block> blocks = switchStatement.getBlocks();
        DefaultStack<Expression> localStack = new DefaultStack<Expression>(stack);

        switchCases.sort(SWITCH_CASE_COMPARATOR);

        // Java 14+ switch expressions: every branch leaves its result on the stack and jumps to a
        // common block which returns or stores it (javac has no 'switch expression' bytecode).
        // JD-Core walks the basic blocks with a single stack, so only the value of the last branch
        // would reach the common block. Each branch value is stored in a synthetic local variable
        // and that variable is pushed for the common block, producing:
        //     int j;
        //     switch (x) { case 1: j = 10; break; ... }
        //     return j;
        boolean switchExpression = (majorVersion >= 58) && (basicBlock.getNext() != null);
        List<Statements> caseStatements = new ArrayList<>(switchCases.size());
        List<Expression> caseValues = new ArrayList<>(switchCases.size());

        for (int i=0, len=switchCases.size(); i<len; i++) {
            SwitchCase sc = switchCases.get(i);
            BasicBlock bb = sc.getBasicBlock();
            int j = i + 1;

            while ((j < len) && (bb == switchCases.get(j).getBasicBlock())) {
                j++;
            }

            Statements subStatements = new Statements();

            stack.copy(localStack);
            makeStatements(watchdog, bb, subStatements, jumps);
            replacePreOperatorWithPostOperator(subStatements);

            if (switchExpression) {
                if ((stack.size() == localStack.size() + 1) && (stack.peek().getType() != null)) {
                    Expression value = stack.pop();
                    caseStatements.add(subStatements);
                    caseValues.add(value);
                } else if (terminates(subStatements)) {
                    // The branch returns or throws by itself ('default -> throw new MatchException'):
                    // it does not contribute a value to the common block
                    caseStatements.add(subStatements);
                    caseValues.add(null);
                } else {
                    switchExpression = false;
                    caseStatements.add(subStatements);
                    caseValues.add(null);
                }
            } else {
                // Plain 'switch' statement: the branches are still recorded, they are needed to
                // rewrite a pattern matching switch as a chain of 'instanceof' tests
                caseStatements.add(subStatements);
                caseValues.add(null);
            }

            if (sc.isDefaultCase()) {
                blocks.add(new SwitchStatement.LabelBlock(SwitchStatement.DEFAULT_LABEL, subStatements));
            } else if (j == i + 1) {
                SwitchStatement.Label label = new SwitchStatement.ExpressionLabel(new IntegerConstantExpression(conditionType, sc.getValue()));
                blocks.add(new SwitchStatement.LabelBlock(label, subStatements));
            } else {
                DefaultList<SwitchStatement.Label> labels = new DefaultList<>(j - i);

                for (; i<j; i++) {
                    labels.add(new SwitchStatement.ExpressionLabel(new IntegerConstantExpression(conditionType, switchCases.get(i).getValue())));
                }

                blocks.add(new SwitchStatement.MultiLabelsBlock(labels, subStatements));
                i--;
            }
        }

        if (condition instanceof ClassFileSwitchBootstrapsExpression) {
            // Java 21 pattern matching for 'switch': the 'switch' is built on the index returned by
            // 'java.lang.runtime.SwitchBootstraps', so it is rebuilt as an 'instanceof' chain
            if (rewritePatternMatchingSwitch(statements, switchStatement, (ClassFileSwitchBootstrapsExpression) condition, caseStatements, caseValues)) {
                // Every branch returns or throws: the common block is not reachable anymore
                return;
            }
        }

        if (switchExpression) {
            // Replace the values left on the stack by assignments to a synthetic local variable
            AttributeCode attributeCode = basicBlock.getControlFlowGraph().getMethod().<AttributeCode>getAttribute("Code");
            int index = attributeCode.getMaxLocals() + switchVariableCount++;
            Type valueType = getSwitchExpressionValueType(basicBlock, caseValues);
            AbstractLocalVariable localVariable = localVariableMaker.getLocalVariableInAssignment(typeBounds, index, basicBlock.getFromOffset(), valueType);

            // 'AbstractLocalVariable' considers that a variable created with offset 0 is already
            // declared (it is the case for local variables initialized at the beginning of a method)
            localVariable.setDeclared(false);

            for (int i = 0, len = caseStatements.size(); i < len; i++) {
                Expression value = caseValues.get(i);
                Statements caseStatement = caseStatements.get(i);

                if (value == null) {
                    // Branch already terminates with a 'return' or a 'throw' statement
                    continue;
                }

                ExpressionStatement assignment = byteCodeParser.createStoreStatement(value.getLineNumber(), basicBlock.getFromOffset(), localVariable, value);
                // Insert before the 'break' added by the switch parsing, then make sure the branch
                // ends with a 'break' so that cases do not fall through into each other.
                int position = caseStatement.size();

                if ((position > 0) && caseStatement.getLast().isBreakStatement()) {
                    position--;
                }

                caseStatement.add(position, assignment);

                if (caseStatement.isEmpty() || !caseStatement.getLast().isBreakStatement()) {
                    caseStatement.add(BreakStatement.BREAK);
                }
            }

            // Value consumed by the common block (return, assignment, ...)
            stack.push(new ClassFileLocalVariableReferenceExpression(basicBlock.getFirstLineNumber(), basicBlock.getFromOffset(), localVariable));
        }

        int size = statements.size();

        if ((size > 3) && condition.isLocalVariableReferenceExpression() && statements.get(size-2).isSwitchStatement()) {
            // Check pattern & make 'switch-string'
            SwitchStatementMaker.makeSwitchString(localVariableMaker, statements, switchStatement);
        } else if (condition.isArrayExpression()) {
            // Check pattern & make 'switch-enum'
            SwitchStatementMaker.makeSwitchEnum(bodyDeclaration, switchStatement);
        }

        makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
    }

    /**
     * Rewrite a Java 21 pattern matching 'switch' as an equivalent chain of 'instanceof' tests.
     * <p>
     * 'SwitchBootstraps.typeSwitch(selector, restartIndex)' returns the index of the first case type
     * matched by the selector (-1 when the selector is 'null'), so the code generated by javac
     * <pre>
     *     switch (SwitchBootstraps.typeSwitch(o, 0)) { case 0: ...; case 1: ...; default: ...; }
     * </pre>
     * is rewritten as
     * <pre>
     *     if (o == null) { ... } else if (o instanceof Type0) { ... } else { ... }
     * </pre>
     * When the switch contains guarded patterns ('when' clauses), javac restarts the matching from
     * an index stored in a local variable: the tests are then prefixed by 'restartIndex &lt;= index'.
     * <p>
     * When the rewritten branches all return or throw by themselves (the usual case: javac ends
     * every branch of a pattern matching switch expression with a 'goto' to the common return
     * block), the common block is not reachable anymore and <code>true</code> is returned so that
     * the caller can skip it.
     */
    protected boolean rewritePatternMatchingSwitch(Statements statements, SwitchStatement switchStatement,
            ClassFileSwitchBootstrapsExpression bootstraps, List<Statements> caseStatements, List<Expression> caseValues) {
        List<SwitchStatement.Block> blocks = switchStatement.getBlocks();
        Expression selector = bootstraps.getSelector();
        Expression restartIndex = bootstraps.getRestartIndex();
        List<Type> caseTypes = bootstraps.getCaseTypes();
        List<String> enumerationConstants = bootstraps.getEnumerationConstants();
        Type enumerationType = bootstraps.getEnumerationType();
        boolean enumeration = (enumerationType != null);
        int caseCount = enumeration ? enumerationConstants.size() : ((caseTypes == null) ? 0 : caseTypes.size());

        if ((selector == null) || (caseCount == 0) || (blocks == null) || blocks.isEmpty() || statements.isEmpty() || !statements.getLast().isSwitchStatement()) {
            return false;
        }

        int lineNumber = switchStatement.getCondition().getLineNumber();
        // A guarded pattern ('when' clause) makes javac restart the matching from an index stored in
        // a local variable: the tests are then prefixed by 'restartIndex <= caseIndex'
        boolean guarded = false;

        if (restartIndex instanceof ClassFileLocalVariableReferenceExpression) {
            LocalVariableAssignmentSearcher searcher = new LocalVariableAssignmentSearcher(((ClassFileLocalVariableReferenceExpression) restartIndex).getLocalVariable());

            switchStatement.accept(searcher);
            guarded = searcher.isFound();
        }

        int size = blocks.size();
        Expression[] conditions = new Expression[size];
        // 'null' when the branch does not produce a value (it returns or throws by itself)
        Expression[] values = new Expression[size];
        boolean allTerminate = true;

        // First pass: validate the whole switch, a partial rewrite would drop branches
        for (int i = 0; i < size; i++) {
            SwitchStatement.Block block = blocks.get(i);

            if (!(block instanceof SwitchStatement.LabelBlock)) {
                return false;
            }

            SwitchStatement.Label label = ((SwitchStatement.LabelBlock) block).getLabel();
            BaseStatement body = block.getStatements();

            values[i] = getCaseValue(caseStatements, caseValues, body);

            if ((values[i] == null) && !terminates(body)) {
                allTerminate = false;
            }

            if (label == SwitchStatement.DEFAULT_LABEL) {
                // The 'default' branch is turned into the last 'else' of the chain (second pass)
                continue;
            }

            if (!(label instanceof SwitchStatement.ExpressionLabel)) {
                return false;
            }

            Expression labelExpression = ((SwitchStatement.ExpressionLabel) label).getExpression();

            if (!labelExpression.isIntegerConstantExpression()) {
                return false;
            }

            int index = ((IntegerConstantExpression) labelExpression).getIntegerValue();

            if (index == -1) {
                // 'case null'
                conditions[i] = new BinaryOperatorExpression(lineNumber, PrimitiveType.TYPE_BOOLEAN, selector, "==", new NullExpression(lineNumber, selector.getType()), 8);
            } else if ((index >= 0) && (index < caseCount)) {
                if (enumeration) {
                    String name = enumerationConstants.get(index);

                    conditions[i] = new BinaryOperatorExpression(lineNumber, PrimitiveType.TYPE_BOOLEAN, selector, "==",
                        new FieldReferenceExpression(enumerationType, new ObjectTypeReferenceExpression(lineNumber, (ObjectType) enumerationType),
                            enumerationType.getInternalName(), name, "L" + enumerationType.getInternalName() + ";"), 8);
                } else {
                    conditions[i] = new InstanceOfExpression(lineNumber, selector, caseTypes.get(index));
                }

                if (guarded) {
                    conditions[i] = new BinaryOperatorExpression(lineNumber, PrimitiveType.TYPE_BOOLEAN,
                        new BinaryOperatorExpression(lineNumber, PrimitiveType.TYPE_INT, restartIndex, "<=", new IntegerConstantExpression(PrimitiveType.TYPE_INT, index), 10),
                        "&&", conditions[i], 13);
                }
            } else {
                return false;
            }
        }

        // Second pass: build the 'if' chain. javac usually puts the 'default' branch first in the
        // block list, but it must become the last 'else', so it is used as the initial value of the
        // chain and the other branches are prepended to it, from the last one to the first one.
        int defaultIndex = -1;

        for (int i = 0; i < size; i++) {
            if (conditions[i] == null) {
                defaultIndex = i;
            }
        }

        BaseStatement chain = (defaultIndex == -1) ? null : getBranchBody(blocks.get(defaultIndex), values[defaultIndex]);

        for (int i = size - 1; i >= 0; i--) {
            if (i != defaultIndex) {
                chain = new IfElseStatement(conditions[i], getBranchBody(blocks.get(i), values[i]), chain);
            }
        }

        if (!(chain instanceof Statement)) {
            return false;
        }

        statements.set(statements.size() - 1, (Statement) chain);

        if (!guarded) {
            // The restart index is only used by the bootstrap method call: its initialization is
            // now dead code
            removeRestartIndexInitialization(statements, restartIndex);
        }

        if (allTerminate) {
            // Every branch returns or throws: the common block and everything after it is
            // unreachable, and walking it would trip over the exception handlers of the method
            return true;
        }

        return false;
    }

    /** Builds the statements of a 'switch' branch rewritten as an 'if' branch */
    protected BaseStatement getBranchBody(SwitchStatement.Block block, Expression value) {
        BaseStatement body = removeTrailingBreak(block.getStatements());

        return (value == null) ? body : addReturnStatement(body, value);
    }

    /**
     * Removes the initialization of the 'restart' index of a pattern matching switch
     * ({@code int restart = 0;} generated by javac before the bootstrap method call).
     */
    protected void removeRestartIndexInitialization(Statements statements, Expression restartIndex) {
        if (!(restartIndex instanceof ClassFileLocalVariableReferenceExpression)) {
            return;
        }

        AbstractLocalVariable localVariable = ((ClassFileLocalVariableReferenceExpression) restartIndex).getLocalVariable();

        for (int i = statements.size() - 1; i >= 0; i--) {
            Expression expression = statements.get(i).getExpression();

            if (expression.isBinaryOperatorExpression() && "=".equals(((BinaryOperatorExpression) expression).getOperator())) {
                Expression leftExpression = ((BinaryOperatorExpression) expression).getLeftExpression();

                if ((leftExpression instanceof ClassFileLocalVariableReferenceExpression) &&
                        (((ClassFileLocalVariableReferenceExpression) leftExpression).getLocalVariable() == localVariable)) {
                    statements.remove(i);
                    // The variable is not referenced anymore: drop its declaration too
                    localVariableMaker.removeLocalVariable(localVariable);
                    return;
                }
            }
        }
    }

    /** Returns the value produced by a 'switch' branch, or <code>null</code> if it does not produce any */
    protected static Expression getCaseValue(List<Statements> caseStatements, List<Expression> caseValues, BaseStatement body) {
        if ((caseStatements == null) || (caseValues == null)) {
            return null;
        }

        for (int i = 0, len = caseStatements.size(); i < len; i++) {
            if (caseStatements.get(i) == body) {
                return (i < caseValues.size()) ? caseValues.get(i) : null;
            }
        }

        return null;
    }

    /** Appends a 'return' statement to the statements of a branch rewritten as an 'if' branch */
    protected static BaseStatement addReturnStatement(BaseStatement body, Expression value) {
        Statements returnStatements;

        if (body instanceof Statements) {
            returnStatements = (Statements) body;
        } else {
            returnStatements = new Statements();

            if (body != null) {
                returnStatements.add((Statement) body);
            }
        }

        int lineNumber = value.getLineNumber();

        if (lineNumber < 0) {
            lineNumber = UNKNOWN_LINE_NUMBER;
        }

        returnStatements.add(new ReturnExpressionStatement(lineNumber, value));

        return returnStatements;
    }

    /** Search an assignment of a given local variable ('restart' index of a pattern matching switch) */
    protected static class LocalVariableAssignmentSearcher extends AbstractJavaSyntaxVisitor {
        protected final AbstractLocalVariable localVariable;
        protected boolean found;

        public LocalVariableAssignmentSearcher(AbstractLocalVariable localVariable) {
            this.localVariable = localVariable;
        }

        public boolean isFound() {
            return found;
        }

        @Override
        public void visit(ExpressionStatement statement) {
            Expression expression = statement.getExpression();

            if (expression.isBinaryOperatorExpression() && "=".equals(((BinaryOperatorExpression) expression).getOperator())) {
                Expression leftExpression = ((BinaryOperatorExpression) expression).getLeftExpression();

                if ((leftExpression instanceof ClassFileLocalVariableReferenceExpression) &&
                        (((ClassFileLocalVariableReferenceExpression) leftExpression).getLocalVariable() == localVariable)) {
                    found = true;
                }
            }
        }
    }

    /** Returns true when the statements end with a 'return' or a 'throw' statement */
    protected static boolean terminates(BaseStatement statement) {
        return (statement instanceof Statements) && terminates((Statements) statement);
    }

    /** Returns true when the statements end with a 'return' or a 'throw' statement */
    protected static boolean terminates(Statements statements) {
        if (statements.isEmpty()) {
            return false;
        }

        Statement last = statements.getLast();

        return last.isReturnStatement() || last.isReturnExpressionStatement() || last.isThrowStatement();
    }

    /** Remove the 'break' statements added by the switch parsing, they are invalid in an 'if' */
    protected BaseStatement removeTrailingBreak(BaseStatement statement) {
        if (statement instanceof Statements) {
            Statements subStatements = (Statements) statement;

            while (!subStatements.isEmpty() && (subStatements.getLast() instanceof BreakStatement)) {
                subStatements.removeLast();
            }
        }

        return statement;
    }

    /**
     * Compute the type of the synthetic local variable which stores the value of a Java 14+ switch
     * expression. The values pushed by the branches only have an inferred type ('int' constants are
     * typed 'maybe_boolean', 'maybe_byte'...), so the type is deduced from all the branches, then
     * from the method return type when the value is directly returned.
     */

    protected Type getSwitchExpressionValueType(BasicBlock basicBlock, List<Expression> values) {
        Type type = null;

        for (int i = 0, len = values.size(); i < len; i++) {
            if (values.get(i) == null) {
                // Branch that returns or throws by itself
                continue;
            }

            Type valueType = values.get(i).getType();

            if (valueType != null) {
                type = (type == null) ? valueType : mergeSwitchExpressionType(type, valueType);
            }
        }

        if (type == null) {
            return ObjectType.TYPE_OBJECT;
        }

        BasicBlock next = basicBlock.getNext();

        if ((next != null) && next.matchType(TYPE_RETURN_VALUE) && (returnedType != null) && (returnedType.isPrimitiveType() == type.isPrimitiveType())) {
            // 'return switch (...) { case 1 -> 1; ... }' : the method signature is more accurate
            // than the type inferred from the values (int, boolean, List<String>...)
            return returnedType;
        }

        if (type.isPrimitiveType() && (type.getDimension() == 0)) {
            // Replace 'maybe_byte', 'maybe_boolean'... by 'int'
            PrimitiveType primitiveType = PrimitiveTypeUtil.getPrimitiveTypeFromFlags(((PrimitiveType) type).getFlags() & PrimitiveType.FLAG_INT);

            if (primitiveType != null) {
                return primitiveType;
            }
        }

        return type;
    }

    protected static Type mergeSwitchExpressionType(Type type1, Type type2) {
        if (type1.equals(type2)) {
            return type1;
        }

        if (type1.isPrimitiveType() && type2.isPrimitiveType()) {
            PrimitiveType primitiveType = PrimitiveTypeUtil.getPrimitiveTypeFromFlags(((PrimitiveType) type1).getFlags() & ((PrimitiveType) type2).getFlags());

            return (primitiveType == null) ? PrimitiveType.TYPE_INT : primitiveType;
        }

        int dimension = Math.max(type1.getDimension(), type2.getDimension());

        if (type1.isObjectType() && type2.isObjectType() && (type1.getDimension() == type2.getDimension()) && type1.getInternalName().equals(type2.getInternalName())) {
            return type1;
        }

        return ObjectType.TYPE_OBJECT.createType(dimension);
    }

    @SuppressWarnings("unchecked")
    protected void parseTry(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps, boolean jsr, boolean eclipse) {
        Statements tryStatements;
        DefaultList<TryStatement.CatchClause> catchClauses = new DefaultList<>();
        Statements finallyStatements = null;
        int assertStackSize = stack.size();

        tryStatements = makeSubStatements(watchdog, basicBlock.getSub1(), statements, jumps);

        for (ExceptionHandler exceptionHandler : basicBlock.getExceptionHandlers()) {
            assert stack.size() == assertStackSize : "parseTry : problem with stack";

            if (exceptionHandler.getInternalThrowableName() == null) {
                // 'finally' handler
                stack.push(FINALLY_EXCEPTION_EXPRESSION);

                finallyStatements = makeSubStatements(watchdog, exceptionHandler.getBasicBlock(), statements, jumps);

                if (!finallyStatements.getFirst().isMonitorEnterStatement()) {
                    removeFinallyStatementsFlag |= (jsr == false);

                    Expression leftExpression = finallyStatements.getFirst().getExpression().getLeftExpression();

                    if (leftExpression.isLocalVariableReferenceExpression()) {
                        Statement statement = finallyStatements.getLast();

                        if (statement.isThrowStatement()) {
                            // Remove synthetic local variable
                            Expression expression = statement.getExpression();

                            if (expression.isLocalVariableReferenceExpression()) {
                                ClassFileLocalVariableReferenceExpression vre1 = (ClassFileLocalVariableReferenceExpression) expression;
                                ClassFileLocalVariableReferenceExpression vre2 = (ClassFileLocalVariableReferenceExpression) leftExpression;

                                if (vre1.getLocalVariable() == vre2.getLocalVariable()) {
                                    localVariableMaker.removeLocalVariable(vre2.getLocalVariable());
                                    // Remove first statement (storage of finally localVariable)
                                    finallyStatements.removeFirst();
                                }
                            }
                        }
                    }

                    // Remove last statement (throw finally localVariable)
                    finallyStatements.removeLast();
                }
            } else {
                stack.push(new NullExpression(typeMaker.makeFromInternalTypeName(exceptionHandler.getInternalThrowableName())));

                Statements catchStatements = new Statements();
                localVariableMaker.pushFrame(catchStatements);

                BasicBlock bb = exceptionHandler.getBasicBlock();
                int lineNumber = bb.getControlFlowGraph().getLineNumber(bb.getFromOffset());
                int index = ByteCodeParser.getExceptionLocalVariableIndex(bb);
                ObjectType ot = typeMaker.makeFromInternalTypeName(exceptionHandler.getInternalThrowableName());
                int offset = bb.getFromOffset();
                byte[] code = bb.getControlFlowGraph().getMethod().<AttributeCode>getAttribute("Code").getCode();

                if (code[offset] == 58) {
                    offset += 2; // ASTORE
                } else {
                    offset++;    // POP, ASTORE_1 ... ASTORE_3
                }

                AbstractLocalVariable exception = localVariableMaker.getExceptionLocalVariable(index, offset, ot);

                makeStatements(watchdog, bb, catchStatements, jumps);
                localVariableMaker.popFrame();
                removeExceptionReference(catchStatements);

                if (lineNumber != UNKNOWN_LINE_NUMBER) {
                    searchFirstLineNumberVisitor.init();
                    searchFirstLineNumberVisitor.visit(catchStatements);
                    if (searchFirstLineNumberVisitor.getLineNumber() == lineNumber) {
                        lineNumber = UNKNOWN_LINE_NUMBER;
                    }
                }

                replacePreOperatorWithPostOperator(catchStatements);

                ClassFileTryStatement.CatchClause cc = new ClassFileTryStatement.CatchClause(lineNumber, ot, exception, catchStatements);

                if (exceptionHandler.getOtherInternalThrowableNames() != null) {
                    for (String name : exceptionHandler.getOtherInternalThrowableNames()) {
                        cc.addType(typeMaker.makeFromInternalTypeName(name));
                    }
                }

                catchClauses.add(cc);
            }
        }

        if (tryStatements.isEmpty() && (stack.size() == assertStackSize + 1)) {
            // The 'try' region only evaluates an expression that leaves a value on the stack: javac
            // generates this shape to convert the exception of a record component accessor into a
            // 'MatchException' ('case Point(int x, int y) -> ...'). Java has no syntax for a 'try'
            // around an expression, so the 'try'/'catch' is dropped and the value is kept.
            makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
            return;
        }

        // 'try', 'try-with-resources' or 'synchronized' ?
        Statement statement = null;

        if ((finallyStatements != null) && (finallyStatements.size() > 0) && finallyStatements.getFirst().isMonitorExitStatement()) {
            statement = SynchronizedStatementMaker.make(localVariableMaker, statements, tryStatements);
        } else {
            if (majorVersion >= 51) { // (majorVersion >= Java 7)
                assert jsr == false;
                statement = TryWithResourcesStatementMaker.make(localVariableMaker, statements, tryStatements, catchClauses, finallyStatements);
            }
            if (statement == null) {
                statement = new ClassFileTryStatement(tryStatements, catchClauses, finallyStatements, jsr, eclipse);
            } else {
                mergeTryWithResourcesStatementFlag = true;
            }
        }

        statements.add(statement);
        makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
    }

    protected void removeExceptionReference(Statements catchStatements) {
        if ((catchStatements.size() > 0) && catchStatements.getFirst().isExpressionStatement()) {
            Expression exp = catchStatements.getFirst().getExpression();

            if (exp.isBinaryOperatorExpression()) {
                if (exp.getLeftExpression().isLocalVariableReferenceExpression() && exp.getRightExpression().isNullExpression()) {
                    catchStatements.removeFirst();
                }
            } else if (exp.isNullExpression()) {
                catchStatements.removeFirst();
            }
        }
    }

    protected void parseJSR(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        int statementCount = statements.size();

        parseByteCode(basicBlock, statements);
        makeStatements(watchdog, basicBlock.getBranch(), statements, jumps);
        makeStatements(watchdog, basicBlock.getNext(), statements, jumps);

        // Remove synthetic local variable
        ExpressionStatement es = (ExpressionStatement)statements.get(statementCount);
        BinaryOperatorExpression boe = (BinaryOperatorExpression)es.getExpression();
        ClassFileLocalVariableReferenceExpression vre = (ClassFileLocalVariableReferenceExpression)boe.getLeftExpression();

        localVariableMaker.removeLocalVariable(vre.getLocalVariable());
        // Remove first statement (storage of JSR return offset)
        statements.remove(statementCount);
    }

    @SuppressWarnings("unchecked")
    protected void parseIf(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        BasicBlock condition = basicBlock.getCondition();

        if (condition.getType() == BasicBlock.TYPE_CONDITION_AND) {
            condition = condition.getSub1();
        }

        if (ByteCodeParser.isAssertCondition(internalTypeName, condition)) {
            Expression cond;

            if (condition == basicBlock.getCondition()) {
                cond = new BooleanExpression(condition.getFirstLineNumber(), false);
            } else {
                condition = basicBlock.getCondition().getSub2();
                condition.inverseCondition();
                makeStatements(watchdog, condition, statements, jumps);
                cond = stack.pop();
            }

            Statements subStatements = makeSubStatements(watchdog, basicBlock.getSub1(), statements, jumps);
            Expression message = null;

            if (subStatements.getFirst().isThrowStatement()) {
                Expression e = subStatements.getFirst().getExpression();
                if (e.isNewExpression()) {
                    BaseExpression parameters = e.getParameters();
                    if ((parameters != null) && !parameters.isList()) {
                        message = parameters.getFirst();
                    }
                }
            }

            statements.add(new AssertStatement(cond, message));
            makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
        } else {
            makeStatements(watchdog, basicBlock.getCondition(), statements, jumps);
            Expression cond = stack.pop();
            DefaultStack<Expression> backup = new DefaultStack<Expression>(stack);
            Statements subStatements = makeSubStatements(watchdog, basicBlock.getSub1(), statements, jumps);
            Expression value = null;

            if (stack.size() == backup.size() + 1) {
                // The 'then' branch left a value on the stack: 'condition ? value : ...'
                value = stack.peek();
            }

            if (stack.size() != backup.size()) {
                stack.copy(backup);
            }

            BasicBlock next = basicBlock.getNext();
            // The value pushed by the 'then' branch is consumed by a 'return' statement when the
            // 'else' branch (or the block targeted by the 'then' branch when there is no 'else')
            // ends with 'return'
            boolean consumedByReturn = returnsValue(next) ||
                (((next == null) || next.matchType(TYPE_END)) && (basicBlock.getSub1() != null) && returnsValue(basicBlock.getSub1().getNext()));

            if ((value != null) && (value.getType() != null) && subStatements.isEmpty() && consumedByReturn && returnsAValue()) {
                // The 'then' branch only pushes a value that is consumed by the 'return' statement
                // built from the 'else' branch. Emit it as a 'return' instead of dropping it; javac
                // produces this shape for pattern matching for 'instanceof' combined with '&&'
                // (Java 16+), ie 'return o instanceof Integer i && i > 0;'.
                Statements returnStatements = new Statements();

                returnStatements.add(new ReturnExpressionStatement(value.getLineNumber(), value));
                statements.add(new IfStatement(cond, returnStatements));
            } else {
                statements.add(new IfStatement(cond, subStatements));
            }

            int index = statements.size();

            makeStatements(watchdog, next, statements, jumps);

            if ((statements.size() == index) && (stack.size() == backup.size() + 1) && endsWithReturn(next) && returnsAValue()) {
                // The 'else' branch only pushes a value that is consumed by the 'return' statement
                // following the 'if' ('if (...) { ... } return value;'): the value used to be
                // dropped, which removed the 'return' of the 'else' path.
                Expression elseValue = stack.pop();

                statements.add(new ReturnExpressionStatement(elseValue.getLineNumber(), elseValue));
            }

            if ((subStatements.size() == 1) &&
                    (index+1 == statements.size()) &&
                    (subStatements.getFirst().isReturnExpressionStatement()) &&
                    (statements.get(index).isReturnExpressionStatement())) {
                Statement cfres1 = subStatements.getFirst();

                if (cond.getLineNumber() >= cfres1.getLineNumber()) {
                    Statement cfres2 = statements.get(index);

                    if (cfres1.getLineNumber() == cfres2.getLineNumber()) {
                        statements.subList(index-1, statements.size()).clear();
                        statements.add(new ReturnExpressionStatement(newTernaryOperatorExpression(
                            cfres1.getLineNumber(), cond, cfres1.getExpression(), cfres2.getExpression())));
                    }
                }
            }
        }
    }

    /** Returns true when the current method (or lambda body) returns a value */
    protected boolean returnsAValue() {
        return (returnedType != null) && !returnedType.equals(PrimitiveType.TYPE_VOID);
    }

    /** Returns true when the block is immediately followed by a 'return' statement */
    protected boolean endsWithReturn(BasicBlock basicBlock) {
        return (basicBlock != null) && (basicBlock.getNext() != null) && basicBlock.getNext().matchType(TYPE_RETURN_VALUE);
    }

    /**
     * Returns true when the value left on the stack by the 'then' branch of an 'if' statement is
     * consumed by a 'return' statement reachable from the 'else' branch.
     */
    protected boolean returnsValue(BasicBlock basicBlock) {
        BasicBlock bb = basicBlock;

        for (int i = 0; (bb != null) && (i < 4); i++) {
            if (bb.matchType(TYPE_RETURN_VALUE)) {
                return true;
            }

            if (!bb.matchType(TYPE_STATEMENTS) || (bb.getPredecessors().size() != 1)) {
                return false;
            }

            bb = bb.getNext();
        }

        return false;
    }

    @SuppressWarnings("unchecked")
    protected void parseLoop(WatchDog watchdog, BasicBlock basicBlock, Statements statements, Statements jumps) {
        BasicBlock sub1 = basicBlock.getSub1();
        BasicBlock updateBasicBlock = null;

        if ((sub1.getType() == TYPE_IF) && (sub1.getCondition() == END)) {
            updateBasicBlock = sub1.getNext();
            sub1 = sub1.getSub1();
        }

        if (sub1.getType() == TYPE_IF) {
            BasicBlock ifBB = sub1;

            if (ifBB.getNext() == LOOP_END) {
                // 'while' or 'for' loop
                makeStatements(watchdog, ifBB.getCondition(), statements, jumps);
                statements.add(LoopStatementMaker.makeLoop(
                    majorVersion, typeBounds, localVariableMaker, basicBlock, statements, stack.pop(),
                    makeSubStatements(watchdog, ifBB.getSub1(), statements, jumps, updateBasicBlock), jumps));
                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                return;
            }

            if (ifBB.getSub1() == LOOP_END) {
                if (ifBB.getNext() == LOOP_START) {
                    // 'do-while' pattern
                    ifBB.getCondition().inverseCondition();

                    Statements subStatements = new Statements();

                    makeStatements(watchdog, ifBB.getCondition(), subStatements, jumps);
                    replacePreOperatorWithPostOperator(subStatements);
                    statements.add(LoopStatementMaker.makeDoWhileLoop(basicBlock, stack.pop(), subStatements, jumps));
                } else {
                    // 'while' or 'for' loop
                    ifBB.getCondition().inverseCondition();
                    makeStatements(watchdog, ifBB.getCondition(), statements, jumps);
                    statements.add(LoopStatementMaker.makeLoop(
                        majorVersion, typeBounds, localVariableMaker, basicBlock, statements, stack.pop(),
                        makeSubStatements(watchdog, ifBB.getNext(), statements, jumps, updateBasicBlock), jumps));
                }

                makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
                return;
            }
        }

        BasicBlock next = sub1.getNext();
        BasicBlock last = sub1;

        while (next.matchType(GROUP_SINGLE_SUCCESSOR) && (next.getPredecessors().size() == 1)) {
            last = next;
            next = next.getNext();
        }

        if ((next == LOOP_START) && (last.getType() == TYPE_IF) && (last.getSub1() == LOOP_END) && (countStartLoop(sub1) == 1)) {
            // 'do-while'
            Statements subStatements;

            last.getCondition().inverseCondition();
            last.setType(TYPE_END);

            if ((sub1.getType() == TYPE_LOOP) && (sub1.getNext() == last) && (countStartLoop(sub1.getSub1()) == 0)) {
                changeEndLoopToStartLoop(new BitSet(), sub1.getSub1());
                subStatements = makeSubStatements(watchdog, sub1.getSub1(), statements, jumps, updateBasicBlock);

                assert subStatements.getLast() == ContinueStatement.CONTINUE : "StatementMaker.parseLoop(...) : unexpected basic block for create a do-while loop";

                subStatements.removeLast();
            } else {
                createDoWhileContinue(last);
                subStatements = makeSubStatements(watchdog, sub1, statements, jumps, updateBasicBlock);
            }

            makeStatements(watchdog, last.getCondition(), subStatements, jumps);
            statements.add(LoopStatementMaker.makeDoWhileLoop(basicBlock, stack.pop(), subStatements, jumps));
        } else {
            // Infinite loop
            statements.add(LoopStatementMaker.makeLoop(
                localVariableMaker, basicBlock, statements, makeSubStatements(watchdog, sub1, statements, jumps, updateBasicBlock), jumps));
        }

        makeStatements(watchdog, basicBlock.getNext(), statements, jumps);
    }

    protected int countStartLoop(BasicBlock bb) {
        int count = 0;

        while (bb.matchType(GROUP_SINGLE_SUCCESSOR)) {
            switch (bb.getType()) {
                case TYPE_SWITCH:
                    for (SwitchCase switchCase : bb.getSwitchCases()) {
                        count += countStartLoop(switchCase.getBasicBlock());
                    }
                    break;
                case TYPE_TRY:
                case TYPE_TRY_JSR:
                case TYPE_TRY_ECLIPSE:
                    count += countStartLoop(bb.getSub1());

                    for (ExceptionHandler exceptionHandler : bb.getExceptionHandlers()) {
                        count += countStartLoop(exceptionHandler.getBasicBlock());
                    }
                    break;
                case TYPE_IF_ELSE:
                case TYPE_TERNARY_OPERATOR:
                    count += countStartLoop(bb.getSub2());
                case TYPE_IF:
                    count += countStartLoop(bb.getSub1());
                    break;
            }

            bb = bb.getNext();
        }

        if (bb.getType() == TYPE_LOOP_START) {
            count++;
        }

        return count;
    }

    protected void createDoWhileContinue(BasicBlock last) {
        boolean change;

        do {
            change = false;

            for (BasicBlock predecessor : last.getPredecessors()) {
                if (predecessor.getType() == TYPE_IF) {
                    BasicBlock l = predecessor.getSub1();

                    if (l.matchType(GROUP_SINGLE_SUCCESSOR)) {
                        BasicBlock n = l.getNext();

                        while (n.matchType(GROUP_SINGLE_SUCCESSOR)) {
                            l = n;
                            n = n.getNext();
                        }

                        if (n == END) {
                            // Transform 'if' to 'if-continue'
                            predecessor.getCondition().inverseCondition();
                            predecessor.setNext(predecessor.getSub1());
                            last.getPredecessors().remove(predecessor);
                            last.getPredecessors().add(l);
                            l.setNext(last);
                            predecessor.setSub1(LOOP_START);
                            change = true;
                        }
                    }
                }
            }
        } while (change);
    }

    protected static void changeEndLoopToStartLoop(BitSet visited, BasicBlock basicBlock) {
        if (!basicBlock.matchType(GROUP_END| TYPE_LOOP_END) && (visited.get(basicBlock.getIndex()) == false)) {
            visited.set(basicBlock.getIndex());

            switch (basicBlock.getType()) {
                case TYPE_CONDITIONAL_BRANCH:
                case TYPE_JSR:
                case TYPE_CONDITION:
                    if (basicBlock.getBranch() == LOOP_END) {
                        basicBlock.setBranch(LOOP_START);
                    } else {
                        changeEndLoopToStartLoop(visited, basicBlock.getBranch());
                    }
                case TYPE_START:
                case TYPE_STATEMENTS:
                case TYPE_GOTO:
                case TYPE_GOTO_IN_TERNARY_OPERATOR:
                case TYPE_LOOP:
                    if (basicBlock.getNext() == LOOP_END) {
                        basicBlock.setNext(LOOP_START);
                    } else {
                        changeEndLoopToStartLoop(visited, basicBlock.getNext());
                    }
                    break;
                case TYPE_TRY_DECLARATION:
                case TYPE_TRY:
                case TYPE_TRY_JSR:
                case TYPE_TRY_ECLIPSE:
                    for (BasicBlock.ExceptionHandler exceptionHandler : basicBlock.getExceptionHandlers()) {
                        if (exceptionHandler.getBasicBlock() == LOOP_END) {
                            exceptionHandler.setBasicBlock(LOOP_START);
                        } else {
                            changeEndLoopToStartLoop(visited, exceptionHandler.getBasicBlock());
                        }
                    }
                    break;
                case TYPE_IF_ELSE:
                case TYPE_TERNARY_OPERATOR:
                    if (basicBlock.getSub2() == LOOP_END) {
                        basicBlock.setSub2(LOOP_START);
                    } else {
                        changeEndLoopToStartLoop(visited, basicBlock.getSub2());
                    }
                case TYPE_IF:
                    if (basicBlock.getSub1() == LOOP_END) {
                        basicBlock.setSub1(LOOP_START);
                    } else {
                        changeEndLoopToStartLoop(visited, basicBlock.getSub1());
                    }
                    if (basicBlock.getNext() == LOOP_END) {
                        basicBlock.setNext(LOOP_START);
                    } else {
                        changeEndLoopToStartLoop(visited, basicBlock.getNext());
                    }
                    break;
                case TYPE_SWITCH:
                case TYPE_SWITCH_DECLARATION:
                    for (SwitchCase switchCase : basicBlock.getSwitchCases()) {
                        if (switchCase.getBasicBlock() == LOOP_END) {
                            switchCase.setBasicBlock(LOOP_START);
                        } else {
                            changeEndLoopToStartLoop(visited, switchCase.getBasicBlock());
                        }
                    }
                    break;
            }
        }
    }

    protected Expression parseTernaryOperator(int lineNumber, Expression condition, Expression exp1, Expression exp2) {
        if (ObjectType.TYPE_CLASS.equals(exp1.getType()) && ObjectType.TYPE_CLASS.equals(exp2.getType()) && condition.isBinaryOperatorExpression()) {

            if (condition.getLeftExpression().isFieldReferenceExpression() && condition.getRightExpression().isNullExpression()) {
                FieldReferenceExpression freCond = (FieldReferenceExpression) condition.getLeftExpression();

                if (freCond.getInternalTypeName().equals(internalTypeName)) {
                    String fieldName = freCond.getName();

                    if (fieldName.startsWith("class$")) {
                        if (condition.getOperator().equals("==") && exp1.isBinaryOperatorExpression() && checkFieldReference(fieldName, exp2)) {
                            if (exp1.getRightExpression().isMethodInvocationExpression() && checkFieldReference(fieldName, exp1.getLeftExpression())) {
                                MethodInvocationExpression mie = (MethodInvocationExpression) exp1.getRightExpression();

                                if (mie.getParameters().isStringConstantExpression() && mie.getName().equals("class$") && mie.getInternalTypeName().equals(internalTypeName)) {
                                    // JDK 1.4.2 '.class' found ==> Convert '(class$java$lang$String == null) ? (class$java$lang$String = TestDotClass.class$("java.lang.String") : class$java$lang$String)' to 'String.class'
                                    return createObjectTypeReferenceDotClassExpression(lineNumber, fieldName, mie);
                                }
                            }
                        } else if (condition.getOperator().equals("!=") && exp2.isBinaryOperatorExpression() && checkFieldReference(fieldName, exp1)) {
                            if (exp2.getRightExpression().isMethodInvocationExpression() && checkFieldReference(fieldName, exp2.getLeftExpression())) {
                                MethodInvocationExpression mie = (MethodInvocationExpression) exp2.getRightExpression();

                                if (mie.getParameters().isStringConstantExpression() && mie.getName().equals("class$") && mie.getInternalTypeName().equals(internalTypeName)) {
                                    // JDK 1.1.8 '.class' found ==> Convert '(class$java$lang$String != null) ? class$java$lang$String : (class$java$lang$String = TestDotClass.class$("java.lang.String"))' to 'String.class'
                                    return createObjectTypeReferenceDotClassExpression(lineNumber, fieldName, mie);
                                }
                            }
                        }
                    }
                }
            }
        }

        return newTernaryOperatorExpression(lineNumber, condition, exp1, exp2);
    }

    protected TernaryOperatorExpression newTernaryOperatorExpression(int lineNumber, Expression condition, Expression expressionTrue, Expression expressionFalse) {
        Type expressionTrueType = expressionTrue.getType();
        Type expressionFalseType = expressionFalse.getType();
        Type type;

        if (expressionTrue.isNullExpression()) {
            type = expressionFalseType;
        } else if (expressionFalse.isNullExpression()) {
            type = expressionTrueType;
        } else if (expressionTrueType.equals(expressionFalseType)) {
            type = expressionTrueType;
        } else if (expressionTrueType.isPrimitiveType() && expressionFalseType.isPrimitiveType()) {
            int flags = ((PrimitiveType)expressionTrueType).getFlags() | ((PrimitiveType)expressionFalseType).getFlags();

            if ((flags & FLAG_DOUBLE) != 0) {
                type = TYPE_DOUBLE;
            } else if ((flags & FLAG_FLOAT) != 0) {
                type = TYPE_FLOAT;
            } else if ((flags & FLAG_LONG) != 0) {
                type = TYPE_LONG;
            } else {
                flags = ((PrimitiveType)expressionTrueType).getFlags() & ((PrimitiveType)expressionFalseType).getFlags();

                if ((flags & FLAG_INT) != 0) {
                    type = TYPE_INT;
                } else if ((flags & FLAG_SHORT) != 0) {
                    type = TYPE_SHORT;
                } else if ((flags & FLAG_CHAR) != 0) {
                    type = TYPE_CHAR;
                } else if ((flags & FLAG_BYTE) != 0) {
                    type = TYPE_BYTE;
                } else {
                    type = MAYBE_BOOLEAN_TYPE;
                }
            }
        } else if (expressionTrueType.isObjectType() && expressionFalseType.isObjectType()) {
            ObjectType ot1 = (ObjectType)expressionTrueType;
            ObjectType ot2 = (ObjectType)expressionFalseType;

            if (typeMaker.isAssignable(typeBounds, ot1, ot2)) {
                type = getTernaryOperatorExpressionType(ot1, ot2);
            } else if (typeMaker.isAssignable(typeBounds, ot2, ot1)) {
                type = getTernaryOperatorExpressionType(ot2, ot1);
            } else {
                type = TYPE_UNDEFINED_OBJECT;
            }
        } else {
            type = TYPE_UNDEFINED_OBJECT;
        }

        return new TernaryOperatorExpression(lineNumber, type, condition, expressionTrue, expressionFalse);
    }

    protected Type getTernaryOperatorExpressionType(ObjectType ot1, ObjectType ot2) {
        if (ot1.getTypeArguments() == null) {
            return ot1;
        } else if (ot2.getTypeArguments() == null) {
            return ot1.createType(null);
        } else if (ot1.isTypeArgumentAssignableFrom(typeBounds, ot2)) {
            return ot1;
        } else if (ot2.isTypeArgumentAssignableFrom(typeBounds, ot1)) {
            return ot1.createType(ot2.getTypeArguments());
        } else {
            return ot1.createType(null);
        }
    }

    protected boolean checkFieldReference(String fieldName, Expression expression) {
        if (expression.isFieldReferenceExpression()) {
            FieldReferenceExpression fre = (FieldReferenceExpression) expression;
            return fre.getName().equals(fieldName) && fre.getInternalTypeName().equals(internalTypeName);
        }

        return false;
    }

    @SuppressWarnings("unchecked")
    protected Expression createObjectTypeReferenceDotClassExpression(int lineNumber, String fieldName, MethodInvocationExpression mie) {
        // Add SYNTHETIC flags to field
        memberVisitor.init(fieldName);

        for (ClassFileFieldDeclaration field : bodyDeclaration.getFieldDeclarations()) {
            field.getFieldDeclarators().accept(memberVisitor);
            if (memberVisitor.found()) {
                field.setFlags(field.getFlags() | Constants.ACC_SYNTHETIC);
                break;
            }
        }

        // Add SYNTHETIC flags to method named 'class$'
        memberVisitor.init("class$");

        for (ClassFileConstructorOrMethodDeclaration member : bodyDeclaration.getMethodDeclarations()) {
            member.accept(memberVisitor);
            if (memberVisitor.found()) {
                member.setFlags(member.getFlags() | Constants.ACC_SYNTHETIC);
                break;
            }
        }

        String typeName = mie.getParameters().getStringValue();
        ObjectType ot = typeMaker.makeFromInternalTypeName(typeName.replace('.', '/'));

        return new TypeReferenceDotClassExpression(lineNumber, ot);
    }

    protected void parseByteCode(BasicBlock basicBlock, Statements statements) {
        byteCodeParser.parse(basicBlock, statements, stack);
    }

    @SuppressWarnings("unchecked")
    protected void replacePreOperatorWithPostOperator(Statements statements) {
        Iterator<Statement> iterator = statements.iterator();

        while (iterator.hasNext()) {
            Statement statement = iterator.next();

            if (statement.getExpression().isPreOperatorExpression()) {
                Expression poe = statement.getExpression();
                String operator = poe.getOperator();

                if ("++".equals(operator) || "--".equals(operator)) {
                    if (statement.isExpressionStatement()) {
                        ExpressionStatement es = (ExpressionStatement) statement;
                        // Replace pre-operator statement with post-operator statement
                        es.setExpression(new PostOperatorExpression(poe.getLineNumber(), poe.getExpression(), operator));
                    } else if (statement.isReturnExpressionStatement()) {
                        ReturnExpressionStatement res = (ReturnExpressionStatement) statement;
                        // Replace pre-operator statement with post-operator statement
                        res.setExpression(new PostOperatorExpression(poe.getLineNumber(), poe.getExpression(), operator));
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    protected void updateJumpStatements(Statements jumps) {
        assert false : "StatementMaker.updateJumpStatements(stmt) : 'jumps' list is not empty";

        Iterator<Statement> iterator = jumps.iterator();

        while (iterator.hasNext()) {
            ClassFileBreakContinueStatement statement = (ClassFileBreakContinueStatement)iterator.next();

            statement.setStatement(new CommentStatement("// Byte code: goto -> " + statement.getTargetOffset()));
        }
    }

    protected static class SwitchCaseComparator implements Comparator<SwitchCase> {
        @Override
        public int compare(SwitchCase sc1, SwitchCase sc2) {
            int diff = sc1.getOffset() - sc2.getOffset();

            if (diff != 0)
                return diff;

            return sc1.getValue() - sc2.getValue();
        }
    }

    protected static class MemberVisitor extends AbstractJavaSyntaxVisitor {
        protected String name;
        protected boolean found;

        public void init(String name) {
            this.name = name;
            this.found = false;
        }

        public boolean found() {
            return found;
        }

        @Override
        public void visit(FieldDeclarator declaration) {
            found |= declaration.getName().equals(name);
        }

        @Override
        public void visit(MethodDeclaration declaration) {
            found |= declaration.getName().equals(name);
        }
    }
}
