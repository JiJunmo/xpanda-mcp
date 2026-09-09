package jmp0.abc.analysis.query;

import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.*;
import jmp0.abc.analysis.workspace.AnalysisProject;
import jmp0.abc.file.clazz.PandaClass;
import jmp0.abc.file.method.PandaMethod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public final class SymbolService {
    List<PandaClass> classes(AnalysisProject project) {
        return project.symbols().classes();
    }

    PandaClass findClass(AnalysisProject project, String name) {
        return project.symbols().clazz(name);
    }

    PandaMethod findMethod(PandaClass clazz, String name) {
        PandaMethod method = clazz.getPandaMethods().get(name);
        if (method == null) throw new AnalysisException("SYMBOL_NOT_FOUND",
                "Method not found: " + name + " in class " + clazz.getName().getContent());
        return method;
    }

    public ListResult<SymbolRef> projectTree(AnalysisProject project) {
        return ListResult.complete(classes(project).stream().map(clazz -> SymbolRef.clazz(clazz.getName().getContent()))
                .sorted(Comparator.comparing(SymbolRef::className)).toList());
    }

    public ClassInfo classInfo(AnalysisProject project, String name) {
        PandaClass clazz = findClass(project, name);
        List<ClassInfo.MethodInfo> methods = new ArrayList<>();
        for (PandaMethod method : clazz.getPandaMethods().values().stream().sorted(Comparator.comparing(m -> m.getName().getContent())).toList()) {
            methods.add(new ClassInfo.MethodInfo(SymbolRef.method(clazz.getName().getContent(), method.getName().getContent()),
                    method.getMethodCode() == null ? null : method.getMethodCode().getNumArgs().intValue()));
        }
        return new ClassInfo(SymbolRef.clazz(clazz.getName().getContent()), methods);
    }
}
