package cn.npu.payment;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class BoundariesTest {
    @Test void noPrivateModulesOrHttpInDomain() {
        var classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("cn.npu.payment");
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                "cn.npu.pricing..", "cn.npu.orders..", "cn.npu.auth..", "cn.npu.dispatch..")
                .because("neighbouring services communicate via contracts").check(classes);
        noClasses().that().haveNameMatching("cn[.]npu[.]payment[.](Ledger|FundFlow|Wallets|Funds|Store)([$].*)?")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.web.bind..", "jakarta.servlet..", "org.springframework.web.client..")
                .because("the domain must remain usable outside an HTTP request").check(classes);
    }
}
