package skadistats.clarity.processor;

import com.palantir.javapoet.ArrayTypeName;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.JavaFile;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import com.palantir.javapoet.TypeSpec;
import com.palantir.javapoet.WildcardTypeName;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import java.io.IOException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Generates {@code *_Event} classes for annotations marked with {@code @GenerateEvent}.
 */
@SupportedAnnotationTypes("*")
public class EventGenerationProcessor extends AbstractProcessor {

    private static final String GENERATE_EVENT = "skadistats.clarity.event.GenerateEvent";

    private static final ClassName EVENT_BASE = ClassName.get("skadistats.clarity.event", "Event");
    private static final ClassName EVENT_LISTENER = ClassName.get("skadistats.clarity.event", "EventListener");
    private static final ClassName RUNNER = ClassName.get("skadistats.clarity.processor.runner", "Runner");

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        try {
            if (!roundEnv.processingOver()) {
                var generateEventType = processingEnv.getElementUtils().getTypeElement(GENERATE_EVENT);
                if (generateEventType != null) {
                    for (var element : roundEnv.getElementsAnnotatedWith(generateEventType)) {
                        if (element.getKind() == ElementKind.ANNOTATION_TYPE) {
                            generateEventClass((TypeElement) element);
                        }
                    }
                }
            }
        } catch (Exception e) {
            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.WARNING,
                    "clarity EventGenerationProcessor internal error: " + e
            );
        }
        return false;
    }

    private void generateEventClass(TypeElement annotationType) {
        var strategy = getGenerateEventStrategy(annotationType);
        var listenerSam = findListenerSam(annotationType);
        if (listenerSam == null) {
            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.ERROR,
                    "@GenerateEvent requires a nested Listener interface with a SAM method",
                    annotationType
            );
            return;
        }

        var filterSam = findFilterSam(annotationType);
        var annotationClassName = ClassName.get(annotationType);
        var pkg = annotationClassName.packageName();
        var generatedName = annotationType.getSimpleName() + "_Event";
        var listenerType = annotationClassName.nestedClass("Listener");
        var filterType = filterSam != null ? annotationClassName.nestedClass("Filter") : null;
        var eventInterface = annotationClassName.nestedClass("Event");

        var superClass = ParameterizedTypeName.get(EVENT_BASE, annotationClassName);
        var listenerSetType = ParameterizedTypeName.get(
                ClassName.get(Set.class),
                ParameterizedTypeName.get(EVENT_LISTENER, annotationClassName)
        );

        TypeSpec eventClass;
        if ("BUCKETED".equals(strategy)) {
            eventClass = generateBucketedEvent(
                    generatedName, annotationType, annotationClassName, superClass,
                    listenerSetType, listenerType, listenerSam, eventInterface
            );
        } else {
            eventClass = generateStandardEvent(
                    generatedName, annotationClassName, superClass,
                    listenerSetType, listenerType, filterType, listenerSam, eventInterface
            );
        }

        try {
            JavaFile.builder(pkg, eventClass)
                    .skipJavaLangImports(true)
                    .build()
                    .writeTo(processingEnv.getFiler());
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.ERROR,
                    "Failed to write generated Event class: " + e.getMessage(),
                    annotationType
            );
        }
    }

    private TypeSpec generateStandardEvent(
            String generatedName,
            ClassName annotationClassName,
            ParameterizedTypeName superClass,
            ParameterizedTypeName listenerSetType,
            ClassName listenerType,
            ClassName filterType,
            ExecutableElement listenerSam,
            ClassName eventInterface
    ) {
        var classBuilder = TypeSpec.classBuilder(generatedName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addJavadoc("Generated dispatcher for {@link $T}; created by the runner, not by user code.\n", annotationClassName)
                .superclass(superClass)
                .addSuperinterface(eventInterface);

        var listenerArrayType = ArrayTypeName.of(listenerType);
        classBuilder.addField(FieldSpec.builder(listenerArrayType, "listeners", Modifier.PRIVATE, Modifier.FINAL).build());

        var ctor = MethodSpec.constructorBuilder()
                .addJavadoc("Called by the runner with the listeners registered for this event.\n")
                .addModifiers(Modifier.PUBLIC)
                .addParameter(RUNNER, "runner")
                .addParameter(ParameterizedTypeName.get(ClassName.get(Class.class), annotationClassName), "eventType")
                .addParameter(listenerSetType, "listenerSet")
                .addStatement("super(runner, eventType, listenerSet)")
                .addStatement("var els = listeners()");

        ctor.addStatement("listeners = new $T[els.length]", listenerType);

        ctor.beginControlFlow("for (int i = 0; i < els.length; i++)");
        ctor.addStatement("listeners[i] = ($T) els[i].getListenerSam()", listenerType);
        ctor.endControlFlow();

        classBuilder.addMethod(ctor.build());

        var raiseParams = listenerSam.getParameters().stream()
                .map(p -> ParameterSpec.builder(TypeName.get(p.asType()), p.getSimpleName().toString()).build())
                .collect(Collectors.toList());

        var paramNames = listenerSam.getParameters().stream()
                .map(p -> p.getSimpleName().toString())
                .collect(Collectors.joining(", "));

        var raise = MethodSpec.methodBuilder("raise")
                .addModifiers(Modifier.PUBLIC)
                .addParameters(raiseParams)
                .beginControlFlow("for (int i = 0; i < listeners.length; i++)");

        if (filterType != null) {
            raise.addStatement("var f = ($T) listeners()[i].getFilterSam()", filterType);
            raise.beginControlFlow("if (f != null && !f.test($L))", paramNames)
                    .addStatement("continue")
                    .endControlFlow();
        }

        raise.beginControlFlow("try")
                .addStatement("listeners[i].invoke($L)", paramNames)
                .nextControlFlow("catch ($T t)", Throwable.class)
                .addStatement("handleListenerException(i, t)")
                .endControlFlow()
                .endControlFlow();

        classBuilder.addMethod(raise.build());

        return classBuilder.build();
    }

    private TypeSpec generateBucketedEvent(
            String generatedName,
            TypeElement annotationType,
            ClassName annotationClassName,
            ParameterizedTypeName superClass,
            ParameterizedTypeName listenerSetType,
            ClassName listenerType,
            ExecutableElement listenerSam,
            ClassName eventInterface
    ) {
        var valueMethod = findAnnotationValueMethod(annotationType);
        if (valueMethod == null) {
            processingEnv.getMessager().printMessage(
                    Diagnostic.Kind.ERROR,
                    "BUCKETED strategy requires a value() method on the annotation",
                    annotationType
            );
            return TypeSpec.classBuilder(generatedName).build();
        }

        var valueReturnType = valueMethod.getReturnType();
        TypeName bucketKeyBound = extractClassBound(valueReturnType);

        var entryClass = TypeSpec.classBuilder("Entry")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .addField(int.class, "listenerIndex", Modifier.FINAL)
                .addField(listenerType, "listener", Modifier.FINAL)
                .addMethod(MethodSpec.constructorBuilder()
                        .addParameter(int.class, "listenerIndex")
                        .addParameter(listenerType, "listener")
                        .addStatement("this.listenerIndex = listenerIndex")
                        .addStatement("this.listener = listener")
                        .build())
                .build();

        var entryArrayType = ArrayTypeName.of(ClassName.bestGuess("Entry"));
        var classWildcard = ParameterizedTypeName.get(
                ClassName.get(Class.class),
                WildcardTypeName.subtypeOf(bucketKeyBound)
        );

        var classBuilder = TypeSpec.classBuilder(generatedName)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addJavadoc("Generated dispatcher for {@link $T}; created by the runner, not by user code.\n", annotationClassName)
                .superclass(superClass)
                .addSuperinterface(eventInterface)
                .addType(entryClass)
                .addField(FieldSpec.builder(entryArrayType, "EMPTY", Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                        .initializer("new Entry[0]")
                        .build())
                .addField(FieldSpec.builder(
                        ParameterizedTypeName.get(ClassName.get(java.util.Map.class), classWildcard, entryArrayType),
                        "byClass", Modifier.PRIVATE, Modifier.FINAL
                ).build())
                .addField(FieldSpec.builder(entryArrayType, "wildcardEntries", Modifier.PRIVATE, Modifier.FINAL).build());

        var ctor = MethodSpec.constructorBuilder()
                .addJavadoc("Called by the runner with the listeners registered for this event.\n")
                .addModifiers(Modifier.PUBLIC)
                .addParameter(RUNNER, "runner")
                .addParameter(ParameterizedTypeName.get(ClassName.get(Class.class), annotationClassName), "eventType")
                .addParameter(listenerSetType, "listenerSet")
                .addStatement("super(runner, eventType, listenerSet)")
                .addStatement("var els = listeners()")
                .addStatement("$T<$T, $T<Entry>> buckets = new $T<>()",
                        java.util.Map.class, classWildcard, java.util.List.class, java.util.HashMap.class)
                .addStatement("$T<Entry> wildcards = new $T<>()", java.util.List.class, java.util.ArrayList.class)
                .beginControlFlow("for (int i = 0; i < els.length; i++)")
                .addStatement("var msgClass = els[i].getAnnotation().value()")
                .addStatement("var entry = new Entry(i, ($T) els[i].getListenerSam())", listenerType)
                .beginControlFlow("if (msgClass == $T.class)", bucketKeyBound)
                .addStatement("wildcards.add(entry)")
                .nextControlFlow("else")
                .addStatement("buckets.computeIfAbsent(msgClass, k -> new $T<>()).add(entry)", java.util.ArrayList.class)
                .endControlFlow()
                .endControlFlow()
                .addStatement("this.byClass = new $T<>()", java.util.HashMap.class)
                .beginControlFlow("for (var e : buckets.entrySet())")
                .addStatement("this.byClass.put(e.getKey(), e.getValue().toArray(EMPTY))")
                .endControlFlow()
                .addStatement("this.wildcardEntries = wildcards.toArray(EMPTY)");

        classBuilder.addMethod(ctor.build());

        classBuilder.addMethod(MethodSpec.methodBuilder("isListenedTo")
                .addModifiers(Modifier.PUBLIC)
                .returns(boolean.class)
                .addParameter(classWildcard, "messageClass")
                .addStatement("return byClass.containsKey(messageClass) || wildcardEntries.length > 0")
                .build());

        var raiseParams = listenerSam.getParameters().stream()
                .map(p -> ParameterSpec.builder(TypeName.get(p.asType()), p.getSimpleName().toString()).build())
                .collect(Collectors.toList());

        var firstParamName = listenerSam.getParameters().get(0).getSimpleName().toString();
        var paramNames = listenerSam.getParameters().stream()
                .map(p -> p.getSimpleName().toString())
                .collect(Collectors.joining(", "));

        var raise = MethodSpec.methodBuilder("raise")
                .addModifiers(Modifier.PUBLIC)
                .addParameters(raiseParams)
                .addStatement("var bucket = byClass.get($L.getClass())", firstParamName)
                .beginControlFlow("if (bucket != null)")
                .beginControlFlow("for (var e : bucket)")
                .beginControlFlow("try")
                .addStatement("e.listener.invoke($L)", paramNames)
                .nextControlFlow("catch ($T t)", Throwable.class)
                .addStatement("handleListenerException(e.listenerIndex, t)")
                .endControlFlow()
                .endControlFlow()
                .endControlFlow()
                .beginControlFlow("for (var e : wildcardEntries)")
                .beginControlFlow("try")
                .addStatement("e.listener.invoke($L)", paramNames)
                .nextControlFlow("catch ($T t)", Throwable.class)
                .addStatement("handleListenerException(e.listenerIndex, t)")
                .endControlFlow()
                .endControlFlow();

        classBuilder.addMethod(raise.build());

        return classBuilder.build();
    }

    private ExecutableElement findAnnotationValueMethod(TypeElement annotationType) {
        for (var enclosed : annotationType.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.METHOD
                    && enclosed.getSimpleName().contentEquals("value")) {
                return (ExecutableElement) enclosed;
            }
        }
        return null;
    }

    private TypeName extractClassBound(TypeMirror classType) {
        if (classType instanceof DeclaredType dt) {
            var typeArgs = dt.getTypeArguments();
            if (!typeArgs.isEmpty()) {
                var arg = typeArgs.get(0);
                if (arg.getKind() == TypeKind.WILDCARD) {
                    var wildcard = (javax.lang.model.type.WildcardType) arg;
                    if (wildcard.getExtendsBound() != null) {
                        return TypeName.get(wildcard.getExtendsBound());
                    }
                }
                return TypeName.get(arg);
            }
        }
        return TypeName.get(classType);
    }

    private String getGenerateEventStrategy(TypeElement annotationType) {
        for (var am : annotationType.getAnnotationMirrors()) {
            var amType = (TypeElement) am.getAnnotationType().asElement();
            if (amType.getQualifiedName().contentEquals(GENERATE_EVENT)) {
                for (var entry : am.getElementValues().entrySet()) {
                    if (entry.getKey().getSimpleName().contentEquals("strategy")) {
                        return entry.getValue().getValue().toString();
                    }
                }
            }
        }
        return "STANDARD";
    }

    private ExecutableElement findListenerSam(TypeElement annotationType) {
        for (var enclosed : annotationType.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.INTERFACE
                    && enclosed.getSimpleName().contentEquals("Listener")) {
                for (var member : enclosed.getEnclosedElements()) {
                    if (member.getKind() == ElementKind.METHOD) {
                        return (ExecutableElement) member;
                    }
                }
            }
        }
        return null;
    }

    private ExecutableElement findFilterSam(TypeElement annotationType) {
        for (var enclosed : annotationType.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.INTERFACE
                    && enclosed.getSimpleName().contentEquals("Filter")) {
                for (var member : enclosed.getEnclosedElements()) {
                    if (member.getKind() == ElementKind.METHOD) {
                        return (ExecutableElement) member;
                    }
                }
            }
        }
        return null;
    }
}
