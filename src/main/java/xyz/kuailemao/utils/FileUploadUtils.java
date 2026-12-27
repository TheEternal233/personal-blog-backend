package xyz.kuailemao.utils;

import io.minio.*;
import io.minio.errors.*;
import io.minio.messages.DeleteError;
import io.minio.messages.DeleteObject;
import io.minio.messages.Item;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import xyz.kuailemao.constants.Const;
import xyz.kuailemao.constants.ImageConst;
import xyz.kuailemao.domain.response.ResponseResult;
import xyz.kuailemao.enums.UploadEnum;
import xyz.kuailemao.exceptions.FileUploadException;

import java.io.IOException;
import java.io.InputStream;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * @author kuailemao
 * <p>
 * 创建时间：2023/12/26 19:16
 * 文件上传工具类
 */
@Slf4j
@Component
public class FileUploadUtils {

    @Resource
    private MinioClient client;

    @Value("${minio.bucketName}")
    private String bucketName;

    @Value("${minio.endpoint}")
    private String endpoint;

    /**
     * 扩展名与 Content-Type 映射，上传时由服务端决定 Content-Type，不信任客户端传入值
     */
    private static final Map<String, String> CONTENT_TYPE_MAP = Map.of(
            ImageConst.JPG, "image/jpeg",
            ImageConst.JPEG, "image/jpeg",
            ImageConst.PNG, "image/png",
            ImageConst.GIF, "image/gif",
            ImageConst.WEBP, "image/webp"
    );

    /**
     * 上传文件
     *
     * @param uploadEnum 文件枚举
     * @param file       文件
     * @return 上传后的文件地址
     * @throws Exception 异常
     */
    public String upload(UploadEnum uploadEnum, MultipartFile file) throws Exception {
        String contentType = validateFile(uploadEnum, file);
        String extension = getFileExtension(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        String name = UUID.randomUUID().toString();
        try (InputStream stream = file.getInputStream()) {
            PutObjectArgs args = PutObjectArgs.builder()
                    .bucket(bucketName)
                    .headers(Map.of(Const.CONTENT_TYPE, contentType))
                    .object(uploadEnum.getDir() + name + "." + extension)
                    .stream(stream, file.getSize(), -1)
                    .build();
            client.putObject(args);
        }
        return "/" + bucketName + "/" + uploadEnum.getDir() + name + "." + extension;
    }

    /**
     * 上传文件 -- 指定文件名
     *
     * @param uploadEnum 文件枚举
     * @param file       文件
     * @param fileName   文件名 (不带后缀)
     * @return 上传后的文件地址
     */
    public String upload(UploadEnum uploadEnum, MultipartFile file, String fileName) throws FileUploadException, ServerException, InsufficientDataException, ErrorResponseException, IOException, NoSuchAlgorithmException, InvalidKeyException, InvalidResponseException, XmlParserException, InternalException {
        String contentType = validateFile(uploadEnum, file);
        String extension = getFileExtension(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        try (InputStream stream = file.getInputStream()) {
            PutObjectArgs args = PutObjectArgs.builder()
                    .bucket(bucketName)
                    .headers(Map.of(Const.CONTENT_TYPE, contentType))
                    .object(uploadEnum.getDir() + fileName + "." + extension)
                    .stream(stream, file.getSize(), -1)
                    .build();
            client.putObject(args);
        }
        return "/" + bucketName + "/" + uploadEnum.getDir() + fileName + "." + extension;
    }

    /**
     * 上传文件 -- 指定动态存储文件夹 -- 指定文件名
     *
     * @param uploadEnum 文件枚举
     * @param file       文件
     * @param fileName   文件名 (不带后缀)
     * @return 上传后的文件地址
     */
    public String upload(UploadEnum uploadEnum, MultipartFile file, String fileName, String dir) throws FileUploadException, ServerException, InsufficientDataException, ErrorResponseException, IOException, NoSuchAlgorithmException, InvalidKeyException, InvalidResponseException, XmlParserException, InternalException {
        String contentType = validateFile(uploadEnum, file);
        String extension = getFileExtension(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        try (InputStream stream = file.getInputStream()) {
            PutObjectArgs args = PutObjectArgs.builder()
                    .bucket(bucketName)
                    .headers(Map.of(Const.CONTENT_TYPE, contentType))
                    .object(uploadEnum.getDir() + dir + "/" + fileName + "." + extension)
                    .stream(stream, file.getSize(), -1)
                    .build();
            client.putObject(args);
        }
        return "/" + bucketName + "/" + uploadEnum.getDir() + dir + "/" + fileName + "." + extension;
    }

    /**
     * 文件上传合法校验
     *
     * @param uploadEnum 文件枚举
     * @param file       文件
     * @throws FileUploadException 文件上传异常
     */
    public void isCheck(UploadEnum uploadEnum, MultipartFile file) throws FileUploadException {
        if (file.isEmpty()) {
            throw new FileUploadException("上传文件为空");
        }
        // 验证文件大小
        if (verifyTheFileSize(file.getSize(), uploadEnum.getLimitSize())) {
            throw new FileUploadException("上传文件超过限制大小:" + uploadEnum.getLimitSize() + "MB");
        }
    }

    /**
     * 校验文件扩展名及真实文件头，并返回服务端确定的 Content-Type
     */
    private String validateFile(UploadEnum uploadEnum, MultipartFile file) throws FileUploadException {
        isCheck(uploadEnum, file);
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new FileUploadException("上传文件名不能为空");
        }
        String extension = getFileExtension(originalFilename).toLowerCase(Locale.ROOT);
        boolean allowed = uploadEnum.getFormat().stream().anyMatch(ext -> ext.equalsIgnoreCase(extension));
        String contentType = CONTENT_TYPE_MAP.get(extension);
        if (!allowed || contentType == null) {
            log.error("--------------------上传文件格式不正确--------------------");
            throw new FileUploadException("上传文件类型错误");
        }
        try (InputStream inputStream = file.getInputStream()) {
            if (!matchesImageHeader(inputStream, extension)) {
                log.error("--------------------上传文件内容与扩展名不匹配--------------------");
                throw new FileUploadException("上传文件内容与扩展名不匹配");
            }
        } catch (IOException e) {
            log.error("读取上传文件失败", e);
            throw new FileUploadException("读取上传文件失败");
        }
        return contentType;
    }

    /**
     * 根据文件头魔数判断图片真实类型
     */
    private boolean matchesImageHeader(InputStream inputStream, String extension) throws IOException {
        byte[] header = inputStream.readNBytes(12);
        return switch (extension) {
            case ImageConst.JPG, ImageConst.JPEG ->
                    header.length >= 3 && (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF;
            case ImageConst.PNG -> header.length >= 8
                    && (header[0] & 0xFF) == 0x89 && header[1] == 'P' && header[2] == 'N' && header[3] == 'G'
                    && header[4] == 0x0D && header[5] == 0x0A && header[6] == 0x1A && header[7] == 0x0A;
            case ImageConst.GIF -> header.length >= 4
                    && header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8';
            case ImageConst.WEBP -> header.length >= 12
                    && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                    && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P';
            default -> false;
        };
    }

    /**
     * 获取文件后缀
     *
     * @param originalFilename 文件名
     * @return 文件后缀
     */
    public String getFileExtension(String originalFilename) {
        if (originalFilename == null) return "";
        int dotIndex = originalFilename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == originalFilename.length() - 1) return "";
        return originalFilename.substring(dotIndex + 1);
    }


    public Boolean verifyTheFileSize(Long fileSize, Double limitSize) {
        // 转为相同大小格式
        double formatFileSize = convertFileSizeToMB(fileSize);
        if (formatFileSize < limitSize) {
            return false;
        }
        return true;
    }

    /**
     * B 转 MB
     *
     * @param sizeInBytes 文件大小 B
     * @return 文件大小 MB
     */
    public double convertFileSizeToMB(long sizeInBytes) {
        double sizeInMB = (double) sizeInBytes / (1024 * 1024);
        String formatted = String.format("%.2f", sizeInMB);
        // String转为Long
        return Double.parseDouble(formatted);
    }

    /**
     * 获取目录下的所有文件名称
     *
     * @param dir 目录
     * @return 所有文件全路径名称
     */
    public List<String> listFiles(String dir) {
        // 测试
        dir = dir.endsWith("/") ? dir : dir + "/";
        ListObjectsArgs listObjectsArgs = ListObjectsArgs.builder()
                .bucket(bucketName)
                .prefix(dir)
                .build();
        Iterable<Result<Item>> results = client.listObjects(listObjectsArgs);

        List<String> fileNames = new ArrayList<>();
        results.forEach(result -> {
            Item item;
            try {
                // 提取出文件名
                item = result.get();
                fileNames.add(item.objectName());
            } catch (ErrorResponseException | InsufficientDataException | InternalException | InvalidKeyException |
                     InvalidResponseException | IOException | NoSuchAlgorithmException | ServerException |
                     XmlParserException e) {
                log.error("获取文件出现错误", e);
            }
        });

        return fileNames;
    }

    /**
     * 批量删除
     *
     * @param fileNames 文件名称
     * @return 是否成功
     * @throws Exception 异常
     */
    public boolean deleteFiles(List<String> fileNames) throws Exception {
        List<DeleteObject> deleteObjects = fileNames.stream().map(DeleteObject::new).toList();
        RemoveObjectsArgs removeObjectsArgs = RemoveObjectsArgs.builder()
                .bucket(bucketName)
                .objects(deleteObjects)
                .build();
        Iterable<Result<DeleteError>> results = client.removeObjects(removeObjectsArgs);
        for (Result<DeleteError> result : results) {
            DeleteError error = result.get();
            log.error("文件: " + error.objectName() + "删除错误; ", error.message());
            return false;
        }
        return true;
    }

    /**
     * 单文件删除
     *
     * @param fileName 文件名称
     * @param dir      文件目录
     * @return 是否成功, 成功：true, 失败：false
     */
    public boolean deleteFile(String dir, String fileName) {
        try {
            String objectName = dir + fileName; // 构建完整对象名
            if (!isFileExist(dir, fileName)) {
                log.error("文件 {} 不存在", fileName);
                return false;
            }
            // 执行删除操作
            client.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .build()
            );

            log.info("文件 {} 已成功从 MinIO 中删除", objectName);
            return true;
        } catch (Exception e) {
            log.error("删除 MinIO 文件 {} 失败: {}", fileName, e.getMessage());
            return false;
        }
    }

    /**
     * 文件格式校验
     *
     * @param fileName 文件名称
     * @param format   支持的后辍
     * @return 是否支持
     */
    public boolean isFormatFile(String fileName, List<String> format) {
        for (String s : format) {
            if (fileName.endsWith(s)) {
                return true;
            }
        }
        return false;
    }


    /**
     * 判断文件是否存在
     *
     * @param dir      目录
     * @param fileName 文件名
     * @return 是否存在，存在：true，不存在：false
     */
    public boolean isFileExist(String dir, String fileName) {
        dir = dir.endsWith("/") ? dir : dir + "/";
        ListObjectsArgs listObjectsArgs = ListObjectsArgs.builder()
                .bucket(bucketName)
                .prefix(dir)
                .build();
        Iterable<Result<Item>> results = client.listObjects(listObjectsArgs);

        for (Result<Item> result : results) {
            Item item = null;
            try {
                item = result.get();
            } catch (ErrorResponseException | InsufficientDataException | InternalException | InvalidKeyException |
                     InvalidResponseException | IOException | NoSuchAlgorithmException | ServerException |
                     XmlParserException e) {
                log.error("判断文件是否存在出现错误", e);
            }
            if (item != null && item.objectName().equals(dir + fileName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 完整路径中截取文件名
     *
     * @param path 完整路径
     * @return 文件名
     */
    public String getFileName(String path) {
        return path.substring(path.lastIndexOf("/") + 1);
    }

    /**
     * 文件大小转换(kb)
     *
     * @param fileSize 文件大小
     * @return 文件大小(kb)
     */
    public Double convertFileSizeToKB(Long fileSize) {
        return fileSize / 1024.0;
    }
}