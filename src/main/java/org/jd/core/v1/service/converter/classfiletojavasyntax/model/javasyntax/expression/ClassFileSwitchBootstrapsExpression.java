/*
 * Copyright (c) 2008, 2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives the user the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.core.v1.service.converter.classfiletojavasyntax.model.javasyntax.expression;

import org.jd.core.v1.model.javasyntax.expression.BaseExpression;
import org.jd.core.v1.model.javasyntax.expression.Expression;
import org.jd.core.v1.model.javasyntax.type.ObjectType;
import org.jd.core.v1.model.javasyntax.type.PrimitiveType;
import org.jd.core.v1.model.javasyntax.type.Type;
import org.jd.core.v1.model.javasyntax.type.Types;

import java.util.List;

/**
 * Java 21 pattern matching for 'switch' (JEP 441).
 * <p>
 * 'java.lang.runtime.SwitchBootstraps.typeSwitch' returns the index of the first case type matched
 * by the selector, starting at 'restartIndex' (-1 when the selector is 'null'), while 'enumSwitch'
 * returns the index of the first enumeration constant matched by name. The 'switch' statement built
 * on that index is rewritten as a chain of 'instanceof' (resp. '==') tests, so this expression is
 * only a temporary carrier for the case types: it never reaches the printer.
 */
public class ClassFileSwitchBootstrapsExpression extends ClassFileMethodInvocationExpression {
    protected final List<Type> caseTypes;
    protected final List<String> enumerationConstants;
    protected final Type enumerationType;

    public ClassFileSwitchBootstrapsExpression(int lineNumber, Type type, BaseExpression parameters, List<Type> caseTypes, Type enumerationType, List<String> enumerationConstants) {
        super(lineNumber, null, type, parameters.getFirst(), "java/lang/runtime/SwitchBootstraps",
                (enumerationType == null) ? "typeSwitch" : "enumSwitch", "(Ljava/lang/Object;I)I",
                new Types(ObjectType.TYPE_OBJECT, PrimitiveType.TYPE_INT), parameters);
        this.caseTypes = caseTypes;
        this.enumerationType = enumerationType;
        this.enumerationConstants = enumerationConstants;
    }

    /** The switched value, ie the first parameter of the bootstrap method call */
    public Expression getSelector() {
        return getParameters().getFirst();
    }

    /** The index from which the matching restarts, ie the second parameter of the call */
    public Expression getRestartIndex() {
        BaseExpression parameters = getParameters();

        if ((parameters != null) && parameters.isList() && (parameters.size() > 1)) {
            return parameters.getList().get(1);
        }

        return null;
    }

    public List<Type> getCaseTypes() {
        return caseTypes;
    }

    public Type getEnumerationType() {
        return enumerationType;
    }

    public List<String> getEnumerationConstants() {
        return enumerationConstants;
    }
}
