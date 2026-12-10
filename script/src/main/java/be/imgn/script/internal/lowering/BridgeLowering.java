package be.imgn.script.internal.lowering;

import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.JavaTypes;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Builds the host bridge `f$host` of an exported function `f` whose compound types are all structs with a primary
/// record (milestone 4 design 8.3), as a lowered function of the module class, public, which code generation emits
/// like any other.
///
/// The bridge takes the primary record of each struct parameter in place of its scalars, and the other parameters
/// as they are. It calls every accessor of every record argument, in parameter order (a nested record first stored
/// in a hidden local, each non-null reference component checked as any record read from Java is), then calls `f`
/// with the scalars; a struct result's scalars, the call's value and every register, are then stored in hidden
/// locals, and only then is the result's record built from them, nested records first. So no record's code runs
/// between two register reads (design 7.4), and the host sees only records.
///
/// Every node of the bridge is at the function's name, so that a trap raised in the bridge itself, by an accessor
/// or a record's constructor, reports the line of the function's declaration.
final class BridgeLowering {

    private final RecordLowering records;
    private final Layouts layouts;

    BridgeLowering(RecordLowering records, Layouts layouts) {
        this.records = records;
        this.layouts = layouts;
    }

    /// Returns the host bridge of `function`, a lowered exported function whose struct types have their primary
    /// records in `structRecords`, and whose parameters before lowering were `parameters`.
    BoundFunction bridgeOf(FunctionSymbol function, List<LocalVariable> parameters, StructRecords structRecords) {
        var span = function.nameSpan();
        var bridgeParameters = new ArrayList<LocalVariable>();
        var arguments = new ScalarOperands();
        for (var index = 0; index < parameters.size(); index++) {
            var name = parameters.get(index).name();
            var type = function.parameterTypes().get(index);
            var recordClass = HostBridges.primaryRecordOf(type, structRecords);
            if (recordClass == null) {
                var parameter = new LocalVariable(name, type, LocalKind.PARAMETER, span);
                bridgeParameters.add(parameter);
                arguments.addScalar(new BoundExpression.LocalRead(parameter, span), type);
            } else {
                var recordType = JavaTypes.recordObjectType(recordClass, false);
                var parameter = new LocalVariable(name, recordType, LocalKind.PARAMETER, span);
                bridgeParameters.add(parameter);
                arguments.add(records.fromRecord(parameter, recordClass, type, span), scalarTypesOf(type));
            }
        }
        var expansion = arguments.toExpansion();
        var call = new BoundExpression.Call(function, expansion.scalars(), span);
        var returnType = function.returnType();
        var resultRecord = HostBridges.primaryRecordOf(returnType, structRecords);
        var bridgeParameterTypes =
                bridgeParameters.stream().map(LocalVariable::type).toList();
        var bridgeReturnType = resultRecord == null ? returnType : JavaTypes.recordObjectType(resultRecord, false);
        var symbol = new FunctionSymbol(
                function.name() + ScriptStacks.HOST_BRIDGE_SUFFIX,
                bridgeParameterTypes,
                bridgeReturnType,
                true,
                true,
                span);
        var body = resultRecord == null
                ? scalarResultBody(expansion.prelude(), call, span)
                : recordResultBody(expansion.prelude(), call, resultRecord, span);
        return new BoundFunction(symbol, bridgeParameters, body);
    }

    /// Returns the body of a bridge whose function returns a scalar or nothing: after `prelude`, `call`, whose value
    /// it returns.
    private static BoundBlock scalarResultBody(
            List<BoundStatement> prelude, BoundExpression.Call call, SourceSpan span) {
        var statements = new ArrayList<>(prelude);
        if (call.type() == BuiltinType.UNIT) {
            statements.add(new BoundStatement.ExpressionStatement(call, span));
            return new BoundBlock(statements, null, true, span);
        }
        statements.add(new BoundStatement.Return(call, span));
        return new BoundBlock(statements, null, false, span);
    }

    /// Returns the body of a bridge whose function returns a struct: after `prelude`, `call`, its scalars read into
    /// hidden locals, then the return of the record of `recordClass` built from them.
    private BoundBlock recordResultBody(
            List<BoundStatement> prelude, BoundExpression.Call call, Class<?> recordClass, SourceSpan span) {
        var type = call.type();
        var result = RegisterTransfers.callResult(prelude, call, layouts.layoutOf(type));
        var record = records.recordOf(result.scalars(), type, recordClass, span);
        var statements = new ArrayList<>(result.prelude());
        statements.addAll(record.prelude());
        statements.add(new BoundStatement.Return(record.scalars().getFirst(), span));
        return new BoundBlock(statements, null, false, span);
    }

    private List<Type> scalarTypesOf(Type type) {
        var types = new ArrayList<Type>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            types.add(scalar.type());
        }
        return types;
    }
}
