package local.household.finance;

import java.math.BigDecimal;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.*;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.ToStringSerializer;

@Configuration
public class JsonConfig {
  @Bean
  JsonMapperBuilderCustomizer decimalStrings() {
    return builder -> {
      var module = new SimpleModule();
      module.addSerializer(BigDecimal.class, ToStringSerializer.instance);
      builder.addModule(module);
    };
  }
}
