# المرحلة 1: ترجمة الكود
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY Main.java .
RUN javac -encoding UTF-8 -d out Main.java

# المرحلة 2: صورة التشغيل (أصغر، بدون أدوات الترجمة)
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/out ./classes
COPY templates ./templates
COPY static ./static
RUN mkdir data
ENV BIND_ADDRESS=0.0.0.0
EXPOSE 8080
CMD ["java", "-Dfile.encoding=UTF-8", "-cp", "classes", "Main"]
