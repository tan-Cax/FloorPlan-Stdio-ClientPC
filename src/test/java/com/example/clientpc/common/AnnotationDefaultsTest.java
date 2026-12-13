package com.example.clientpc.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AnnotationDefaultsTest {

    @Test
    void emptyAnnotationContainsTheThreeRequiredArrays() {
        assertThat(AnnotationDefaults.EMPTY_ANNOTATION)
                .isEqualTo("{\"nodes\":[],\"walls\":[],\"openings\":[]}");
    }

    @Test
    void constructorIsPrivate() throws Exception {
        var constructor = AnnotationDefaults.class.getDeclaredConstructor();

        assertThat(java.lang.reflect.Modifier.isPrivate(constructor.getModifiers())).isTrue();
    }
}
