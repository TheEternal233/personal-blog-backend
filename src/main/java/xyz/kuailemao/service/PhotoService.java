package xyz.kuailemao.service;

import com.baomidou.mybatisplus.extension.service.IService;
import org.springframework.web.multipart.MultipartFile;
import xyz.kuailemao.domain.dto.DeletePhotoOrAlbumDTO;
import xyz.kuailemao.domain.dto.PhotoAlbumDTO;
import xyz.kuailemao.domain.entity.Photo;
import xyz.kuailemao.domain.response.ResponseResult;
import xyz.kuailemao.domain.vo.PageVO;
import xyz.kuailemao.domain.vo.PhotoAndAlbumListVO;
import xyz.kuailemao.domain.vo.PhotoBatchUploadVO;

import java.util.List;


/**
 * (Photo)表服务接口
 *
 * @author kuailemao
 * @since 2025-01-16 16:33:07
 */
public interface PhotoService extends IService<Photo> {

    /**
     * 获取后台图片列表（按当前用户隔离）
     * @param pageNum 当前页码
     * @param pageSize 每页数量
     * @param parentId 父相册id
     * @return 图片列表
     */
    PageVO<List<PhotoAndAlbumListVO>> getBackPhotoList(Long pageNum, Long pageSize, Long parentId);

    /**
     * 获取前台图片列表（公开，不按用户隔离）
     * @param pageNum 当前页码
     * @param pageSize 每页数量
     * @param parentId 父相册id
     * @return 图片列表
     */
    PageVO<List<PhotoAndAlbumListVO>> getFrontPhotoList(Long pageNum, Long pageSize, Long parentId);

    /**
     * 创建相册
     * @param albumDTO 相册信息
     * @return 创建结果
     */
    ResponseResult<Void> createAlbum(PhotoAlbumDTO albumDTO);

    /**
     * 上传图片
     * @param file 图片文件
     * @param name 图片名称
     * @param parentId 相册id
     * @return 上传结果
     */
    ResponseResult<Void> uploadPhoto(MultipartFile file, String name, Long parentId);

    /**
     * 批量上传照片（照片名自动取文件名，同批自动去重，单张失败不影响其他）
     * @param files 图片文件数组
     * @param parentId 相册id
     * @return 批量上传结果（成功/失败数量与失败明细）
     */
    ResponseResult<PhotoBatchUploadVO> uploadPhotos(MultipartFile[] files, Long parentId);

    /**
     * 修改相册
     * @param albumDTO 相册信息
     * @return 修改结果
     */
    ResponseResult<Void> updateAlbum(PhotoAlbumDTO albumDTO);

    /**
     * 删除相册或照片
     * @param deletePhotoOrAlbum 相册或照片信息
     * @return 删除结果
     */
    ResponseResult<Void> deletePhotoOrAlbum(DeletePhotoOrAlbumDTO deletePhotoOrAlbum);
}
