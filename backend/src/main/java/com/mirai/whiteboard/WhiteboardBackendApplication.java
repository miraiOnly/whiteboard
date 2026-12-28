package com.mirai.whiteboard;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class WhiteboardBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(WhiteboardBackendApplication.class, args);
	}

}
