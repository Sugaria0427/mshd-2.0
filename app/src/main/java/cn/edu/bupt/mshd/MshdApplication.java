package cn.edu.bupt.mshd;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class MshdApplication {
    public static void main(String[] args) {
        SpringApplication.run(MshdApplication.class, args);
    }
}
