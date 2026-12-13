package cn.npu.pricing;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class BoundariesTest {
    @Test void noPrivateModulesOrHttpInDomain() {
        var classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("cn.npu.pricing");
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "cn.npu.payment..", "cn.npu.orders..", "cn.npu.auth..", "cn.npu.dispatch..")
                .because("neighbouring services communicate via contracts").check(classes);
        noClasses().that().haveNameMatching("cn[.]npu[.]pricing[.](Fares|CityRegistry|Pricing)([$].*)?")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.web.bind..", "jakarta.servlet..", "org.springframework.web.client..")
                .because("the domain must remain usable outside an HTTP request").check(classes);
    }
}
