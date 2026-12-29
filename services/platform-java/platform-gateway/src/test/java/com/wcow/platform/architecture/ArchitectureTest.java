package com.wcow.platform.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 模块依赖方向架构测试。
 *
 * <p>使用 ArchUnit 校验 com.wcow.platform 下生产代码的依赖方向： common 不依赖 app 与 gateway，app 不依赖 gateway，gateway
 * 不依赖 app。
 */
class ArchitectureTest {

  /** 校验各模块包之间的依赖方向符合约定。 */
  @Test
  void moduleDependenciesFollowAllowedDirections() {
    JavaClasses classes =
        new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.wcow.platform");
    // 确保实际导入到待校验类，避免空集合导致规则空跑
    Assertions.assertFalse(classes.isEmpty());

    // common 包不得依赖 app 或 gateway 包
    ArchRule commonRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.common..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.wcow.platform.app..", "com.wcow.platform.gateway..");
    // app 包不得依赖 gateway 包
    ArchRule appRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.app..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("com.wcow.platform.gateway..");
    // gateway 包不得依赖 app 包
    ArchRule gatewayRule =
        ArchRuleDefinition.noClasses()
            .that()
            .resideInAPackage("com.wcow.platform.gateway..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("com.wcow.platform.app..");

    commonRule.check(classes);
    appRule.check(classes);
    gatewayRule.check(classes);
  }
}
