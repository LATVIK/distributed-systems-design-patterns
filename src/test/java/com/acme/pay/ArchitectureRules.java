package com.acme.pay;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.Optional;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "com.acme.pay", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRules {

    private static final String BASE_PACKAGE_PREFIX = "com.acme.pay.";

    @ArchTest
    static final ArchRule entities_stay_internal =
            classes().that().areAnnotatedWith(Entity.class)
                    .should().resideInAPackage("..internal..");

    @ArchTest
    static final ArchRule api_does_not_leak_entities =
            noClasses().that().resideOutsideOfPackages("..internal..", "..shared..")
                    .should().dependOnClassesThat().areAnnotatedWith(Entity.class);

    @ArchTest
    static final ArchRule no_cross_module_repositories =
            noClasses().that().resideInAPackage("..payments..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage(
                            "..ledger.internal..",
                            "..fraud.internal..",
                            "..provider.internal..",
                            "..notifications.internal..",
                            "..reporting.internal.."
                    );

    @ArchTest
    static final ArchRule entity_table_schema_matches_module =
            classes().that().areAnnotatedWith(Entity.class)
                    .should(haveTableSchemaMatchingModule());

    private static ArchCondition<JavaClass> haveTableSchemaMatchingModule() {
        return new ArchCondition<>("be annotated with @Table(schema = \"<module>\") matching its module package") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                String moduleName = extractModuleName(javaClass.getPackageName());
                if (moduleName == null) {
                    events.add(SimpleConditionEvent.violated(
                            javaClass,
                            javaClass.getName() + " does not reside under a module package com.acme.pay.<module>"
                    ));
                    return;
                }

                Optional<Table> tableAnnotation = javaClass.tryGetAnnotationOfType(Table.class);
                if (tableAnnotation.isEmpty()) {
                    events.add(SimpleConditionEvent.violated(
                            javaClass,
                            javaClass.getName() + " is missing @Table(schema = \"" + moduleName + "\")"
                    ));
                    return;
                }

                String actualSchema = tableAnnotation.get().schema();
                if (!moduleName.equals(actualSchema)) {
                    events.add(SimpleConditionEvent.violated(
                            javaClass,
                            String.format(
                                    "%s has @Table(schema = \"%s\"), expected schema \"%s\" matching module",
                                    javaClass.getName(),
                                    actualSchema,
                                    moduleName
                            )
                    ));
                }
            }
        };
    }

    private static String extractModuleName(String packageName) {
        if (!packageName.startsWith(BASE_PACKAGE_PREFIX)) {
            return null;
        }
        String remainder = packageName.substring(BASE_PACKAGE_PREFIX.length());
        int dotIndex = remainder.indexOf('.');
        String module = dotIndex >= 0 ? remainder.substring(0, dotIndex) : remainder;
        return module.isBlank() ? null : module;
    }
}
