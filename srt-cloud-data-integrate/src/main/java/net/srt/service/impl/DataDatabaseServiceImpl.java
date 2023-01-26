package net.srt.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lombok.AllArgsConstructor;
import lombok.SneakyThrows;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
/*import net.srt.api.module.data.development.DataProductionTaskApi;*/
import net.srt.api.module.data.development.DataProductionTaskApi;
import net.srt.api.module.data.development.dto.DataProductionTaskDto;
import net.srt.constants.DataHouseLayer;
import net.srt.constants.MiddleTreeNodeType;
import net.srt.constants.YesOrNo;
import net.srt.convert.DataDatabaseConvert;
import net.srt.dao.DataAccessDao;
import net.srt.dao.DataDatabaseDao;
import net.srt.dto.SqlConsole;
import net.srt.entity.DataAccessEntity;
import net.srt.entity.DataDatabaseEntity;
import net.srt.entity.DataOdsEntity;
import net.srt.framework.common.cache.bean.DataProjectCacheBean;
import net.srt.framework.common.exception.ServerException;
import net.srt.framework.common.page.PageResult;
import net.srt.framework.common.utils.BeanUtil;
import net.srt.framework.common.utils.SqlUtils;
import net.srt.framework.common.utils.TreeNodeVo;
import net.srt.framework.mybatis.service.impl.BaseServiceImpl;
import net.srt.query.DataDatabaseQuery;
import net.srt.service.DataAccessService;
import net.srt.service.DataDatabaseService;
import net.srt.vo.ColumnDescriptionVo;
import net.srt.vo.DataDatabaseVO;
import net.srt.vo.SchemaTableDataVo;
import net.srt.vo.SqlGenerationVo;
import net.srt.vo.TableVo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import srt.cloud.framework.dbswitch.common.type.ProductTypeEnum;
import srt.cloud.framework.dbswitch.common.util.StringUtil;
import srt.cloud.framework.dbswitch.core.model.ColumnDescription;
import srt.cloud.framework.dbswitch.core.model.SchemaTableData;
import srt.cloud.framework.dbswitch.core.model.TableDescription;
import srt.cloud.framework.dbswitch.core.service.IMetaDataByJdbcService;
import srt.cloud.framework.dbswitch.core.service.impl.MetaDataByJdbcServiceImpl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 数据集成-数据库管理
 *
 * @author zrx 985134801@qq.com
 * @since 1.0.0 2022-10-09
 */
@Service
@AllArgsConstructor
public class DataDatabaseServiceImpl extends BaseServiceImpl<DataDatabaseDao, DataDatabaseEntity> implements DataDatabaseService {

	private final DataAccessDao dataAccessDao;
	private final DataAccessService dataAccessService;
	/*private final DataProductionTaskApi productionTaskApi;*/

	@Override
	public PageResult<DataDatabaseVO> page(DataDatabaseQuery query) {
		IPage<DataDatabaseEntity> page = baseMapper.selectPage(getPage(query), getWrapper(query));

		return new PageResult<>(DataDatabaseConvert.INSTANCE.convertList(page.getRecords()), page.getTotal());
	}

	private LambdaQueryWrapper<DataDatabaseEntity> getWrapper(DataDatabaseQuery query) {
		LambdaQueryWrapper<DataDatabaseEntity> wrapper = Wrappers.lambdaQuery();
		wrapper.like(StrUtil.isNotBlank(query.getName()), DataDatabaseEntity::getName, query.getName());
		wrapper.like(StrUtil.isNotBlank(query.getDatabaseName()), DataDatabaseEntity::getDatabaseName, query.getDatabaseName());
		wrapper.eq(query.getDatabaseType() != null, DataDatabaseEntity::getDatabaseType, query.getDatabaseType());
		wrapper.eq(query.getStatus() != null, DataDatabaseEntity::getStatus, query.getStatus());
		wrapper.eq(query.getIsRtApprove() != null, DataDatabaseEntity::getIsRtApprove, query.getIsRtApprove());
		wrapper.eq(query.getProjectId() != null, DataDatabaseEntity::getProjectId, query.getProjectId());
		dataScopeWithoutOrgId(wrapper);
		return wrapper;
	}

	@Override
	public void save(DataDatabaseVO vo) {
		DataDatabaseEntity entity = DataDatabaseConvert.INSTANCE.convert(vo);
		entity.setProjectId(getProjectId());
		setJdbcUrlByEntity(entity);
		baseMapper.insert(entity);
		try {
			testOnline(DataDatabaseConvert.INSTANCE.convert(entity));
		} catch (Exception ignored) {
		}

	}

	@Override
	public void update(DataDatabaseVO vo) {
		DataDatabaseEntity entity = DataDatabaseConvert.INSTANCE.convert(vo);
		LambdaQueryWrapper<DataAccessEntity> dataAccessEntityWrapper = new LambdaQueryWrapper<>();
		dataAccessEntityWrapper.eq(DataAccessEntity::getSourceDatabaseId, vo.getId()).or().eq(DataAccessEntity::getTargetDatabaseId, vo.getId());
		setJdbcUrlByEntity(entity);
		entity.setProjectId(getProjectId());
		List<DataAccessEntity> dataAccessEntities = dataAccessDao.selectList(dataAccessEntityWrapper);
		for (DataAccessEntity dataAccessEntity : dataAccessEntities) {
			//修改数据库的同时，同时修改一下相关的数据接入任务
			dataAccessService.update(dataAccessService.getById(dataAccessEntity.getId()));
		}
		updateById(entity);
		try {
			testOnline(DataDatabaseConvert.INSTANCE.convert(entity));
		} catch (Exception ignored) {
		}
	}

	private void setJdbcUrlByEntity(DataDatabaseEntity entity) {
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(entity.getDatabaseType());
		entity.setJdbcUrl(StringUtil.isBlank(entity.getJdbcUrl()) ? productTypeEnum.getUrl()
				.replace("{host}", entity.getDatabaseIp())
				.replace("{port}", entity.getDatabasePort())
				.replace("{database}", entity.getDatabaseName()) : entity.getJdbcUrl());
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public void delete(List<Long> idList) {
		LambdaQueryWrapper<DataAccessEntity> dataAccessEntityWrapper = new LambdaQueryWrapper<>();
		dataAccessEntityWrapper.in(DataAccessEntity::getSourceDatabaseId, idList).or().in(DataAccessEntity::getTargetDatabaseId, idList).last(" limit 1");
		if (dataAccessDao.selectOne(dataAccessEntityWrapper) != null) {
			throw new ServerException("要删除的数据库中有数据接入任务与之关联，不允许删除！");
		}
		/*for (Long id : idList) {
			DataProductionTaskDto task = productionTaskApi.getByDbId(id).getData();
			if (task != null) {
				throw new ServerException(String.format("删除的数据中有数据生产任务【%s】与之关联，不允许删除！", task.getName()));
			}
		}*/
		removeByIds(idList);
	}

	@Override
	public void testOnline(DataDatabaseVO vo) {
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(vo.getDatabaseType());
		IMetaDataByJdbcService metaDataService = new MetaDataByJdbcServiceImpl(productTypeEnum);
		if (StringUtil.isBlank(vo.getJdbcUrl())) {
			vo.setJdbcUrl(productTypeEnum.getUrl()
					.replace("{host}", vo.getDatabaseIp())
					.replace("{port}", vo.getDatabasePort())
					.replace("{database}", vo.getDatabaseName()));
		}
		metaDataService.testQuerySQL(
				vo.getJdbcUrl(),
				vo.getUserName(),
				vo.getPassword(),
				productTypeEnum.getTestSql()
		);
		if (vo.getId() != null) {
			//更新状态
			baseMapper.changeStatusById(vo.getId(), YesOrNo.YES.getValue());
		}
	}

	@Override
	public List<TableVo> getTablesById(Long id) {
		DataDatabaseEntity dataDatabaseEntity = baseMapper.selectById(id);
		return getTables(dataDatabaseEntity);
	}

	private List<TableVo> getTables(DataDatabaseEntity dataDatabaseEntity) {
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(dataDatabaseEntity.getDatabaseType());
		IMetaDataByJdbcService metaDataService = new MetaDataByJdbcServiceImpl(productTypeEnum);
		List<TableDescription> tableDescriptions = metaDataService.queryTableList(StringUtil.isBlank(dataDatabaseEntity.getJdbcUrl()) ? productTypeEnum.getUrl()
						.replace("{host}", dataDatabaseEntity.getDatabaseIp())
						.replace("{port}", dataDatabaseEntity.getDatabasePort())
						.replace("{database}", dataDatabaseEntity.getDatabaseName()) : dataDatabaseEntity.getJdbcUrl(), dataDatabaseEntity.getUserName(), dataDatabaseEntity.getPassword(),
				ProductTypeEnum.ORACLE.equals(productTypeEnum) ? dataDatabaseEntity.getUserName() : dataDatabaseEntity.getDatabaseName());
		return BeanUtil.copyListProperties(tableDescriptions, TableVo::new);
	}

	@SneakyThrows
	@Override
	public SchemaTableDataVo getTableDataBySql(Integer id, SqlConsole sqlConsole) {
		Statement parse = CCJSqlParserUtil.parse(sqlConsole.getSql());
		if (!(parse instanceof Select)) {
			throw new ServerException("只能执行select查询语句！");
		}
		DataDatabaseEntity dataDatabaseEntity = baseMapper.selectById(id);
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(dataDatabaseEntity.getDatabaseType());
		IMetaDataByJdbcService metaDataService = new MetaDataByJdbcServiceImpl(productTypeEnum);
		SchemaTableData schemaTableData = metaDataService.queryTableDataBySql(StringUtil.isBlank(dataDatabaseEntity.getJdbcUrl()) ? productTypeEnum.getUrl()
				.replace("{host}", dataDatabaseEntity.getDatabaseIp())
				.replace("{port}", dataDatabaseEntity.getDatabasePort())
				.replace("{database}", dataDatabaseEntity.getDatabaseName()) : dataDatabaseEntity.getJdbcUrl(), dataDatabaseEntity.getUserName(), dataDatabaseEntity.getPassword(), sqlConsole.getSql(), 100);
		return SchemaTableDataVo.builder().columns(SqlUtils.convertColumns(schemaTableData.getColumns())).rows(SqlUtils.convertRows(schemaTableData.getColumns(), schemaTableData.getRows())).build();
	}

	@Override
	public List<DataDatabaseVO> listAll() {
		LambdaQueryWrapper<DataDatabaseEntity> wrapper = Wrappers.lambdaQuery();
		dataScopeWithoutOrgId(wrapper);
		return DataDatabaseConvert.INSTANCE.convertList(baseMapper.selectList(wrapper));
	}

	@Override
	public List<TreeNodeVo> listTree(Long id) {
		DataDatabaseEntity entity = baseMapper.selectById(id);
		setJdbcUrlByEntity(entity);
		List<TableVo> tables = getTables(entity);
		List<TreeNodeVo> nodeList = new ArrayList<>(1);
		TreeNodeVo dbNode = new TreeNodeVo();
		nodeList.add(dbNode);
		dbNode.setName(entity.getName());
		dbNode.setDescription(entity.getName());
		dbNode.setLabel(entity.getDatabaseName());
		dbNode.setId(entity.getId());
		dbNode.setIfLeaf(YesOrNo.YES.getValue());
		dbNode.setAttributes(entity);
		List<TreeNodeVo> tableNodes = new ArrayList<>(10);
		dbNode.setChildren(tableNodes);
		for (TableVo table : tables) {
			TreeNodeVo tableNode = new TreeNodeVo();
			tableNode.setLabel(table.getTableName());
			tableNode.setName(table.getTableName());
			tableNode.setDescription(table.getRemarks());
			tableNode.setIfLeaf(YesOrNo.NO.getValue());
			tableNodes.add(tableNode);
		}
		return nodeList;
	}

	@Override
	public List<ColumnDescriptionVo> getColumnInfo(Long id, String tableName) {
		DataDatabaseEntity entity = baseMapper.selectById(id);
		return getColumnDescriptionVos(tableName, entity);
	}

	private List<ColumnDescriptionVo> getColumnDescriptionVos(String tableName, DataDatabaseEntity entity) {
		setJdbcUrlByEntity(entity);
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(entity.getDatabaseType());
		IMetaDataByJdbcService service = new MetaDataByJdbcServiceImpl(productTypeEnum);
		List<ColumnDescription> columnDescriptions = service.queryTableColumnMeta(entity.getJdbcUrl(), entity.getUserName(), entity.getPassword(), ProductTypeEnum.ORACLE.equals(productTypeEnum) ? entity.getUserName() : entity.getDatabaseName(), tableName);
		List<String> pks = service.queryTablePrimaryKeys(entity.getJdbcUrl(), entity.getUserName(), entity.getPassword(), ProductTypeEnum.ORACLE.equals(productTypeEnum) ? entity.getUserName() : entity.getDatabaseName(), tableName);
		return BeanUtil.copyListProperties(columnDescriptions, ColumnDescriptionVo::new, (oldItem, newItem) -> {
			newItem.setFieldName(StringUtil.isNotBlank(newItem.getFieldName()) ? newItem.getFieldName() : newItem.getLabelName());
			if (pks.contains(newItem.getFieldName())) {
				newItem.setPk(true);
			}
		});
	}

	@Override
	public SqlGenerationVo getSqlGeneration(Long id, String tableName, String tableRemarks) {
		DataDatabaseEntity entity = baseMapper.selectById(id);
		return getSqlGenerationVo(tableName, tableRemarks, entity);
	}

	private SqlGenerationVo getSqlGenerationVo(String tableName, String tableRemarks, DataDatabaseEntity entity) {
		setJdbcUrlByEntity(entity);
		ProductTypeEnum productTypeEnum = ProductTypeEnum.getByIndex(entity.getDatabaseType());
		IMetaDataByJdbcService service = new MetaDataByJdbcServiceImpl(productTypeEnum);
		SqlGenerationVo sqlGenerationVo = new SqlGenerationVo();
		sqlGenerationVo.setSqlCreate(service.getTableDDL(entity.getJdbcUrl(), entity.getUserName(), entity.getPassword(), ProductTypeEnum.ORACLE.equals(productTypeEnum) ? entity.getUserName() : entity.getDatabaseName(), tableName));
		List<ColumnDescriptionVo> columns = getColumnDescriptionVos(tableName, entity);
		//TODO 后续做一个模块维护
		String flinkConfig = String.format("   'connector' = 'jdbc',\n" +
				"   'url' = '%s',\n" +
				"   'table-name' = '%s',\n" +
				"   'username' = '%s',\n" +
				"   'password' = '%s'\n" +
				"-- jdbc 模式 flink 目前只支持 MySQL，Oracle，PostgreSQL，Derby", entity.getJdbcUrl(), tableName, entity.getUserName(), entity.getPassword());
		List<ColumnDescription> columnDescriptions = BeanUtil.copyListProperties(columns, ColumnDescription::new);
		sqlGenerationVo.setFlinkSqlCreate(service.getFlinkTableSql(columnDescriptions, ProductTypeEnum.ORACLE.equals(productTypeEnum) ? entity.getUserName() : entity.getDatabaseName(), tableName, tableRemarks, flinkConfig));
		sqlGenerationVo.setSqlSelect(service.getSqlSelect(columnDescriptions, ProductTypeEnum.ORACLE.equals(productTypeEnum) ? entity.getUserName() : entity.getDatabaseName(), tableName, tableRemarks));
		return sqlGenerationVo;
	}

	@Override
	public List<TreeNodeVo> listMiddleDbTree() {
		DataDatabaseEntity entity = new DataDatabaseEntity();
		DataProjectCacheBean project = getProject();
		entity.setDatabaseName(project.getDbName());
		entity.setJdbcUrl(project.getDbUrl());
		entity.setUserName(project.getDbUsername());
		entity.setPassword(project.getDbPassword());
		entity.setName(project.getName() + "<中台库>");
		List<TreeNodeVo> nodeList = new ArrayList<>(1);
		TreeNodeVo dbNode = new TreeNodeVo();
		nodeList.add(dbNode);
		dbNode.setIfLeaf(YesOrNo.YES.getValue());
		dbNode.setName(entity.getDatabaseName());
		dbNode.setLabel(entity.getDatabaseName());
		dbNode.setDescription(entity.getName());
		dbNode.setAttributes(entity);
		dbNode.setType(MiddleTreeNodeType.DB.getValue());
		List<TreeNodeVo> layerList = new ArrayList<>(1);
		dbNode.setChildren(layerList);
		//获取该项目下的所有表
		IMetaDataByJdbcService metaDataService = new MetaDataByJdbcServiceImpl(ProductTypeEnum.MYSQL);
		List<TableDescription> tableList = metaDataService.queryTableList(entity.getJdbcUrl(), entity.getUserName(), entity.getPassword(), entity.getDatabaseName());
		//分层子菜单
		for (DataHouseLayer layer : DataHouseLayer.values()) {
			TreeNodeVo layerNode = new TreeNodeVo();
			layerNode.setIfLeaf(YesOrNo.YES.getValue());
			layerNode.setName(layer.name());
			layerNode.setLabel(layer.name());
			layerNode.setDescription(layer.getName());
			layerNode.setType(MiddleTreeNodeType.LAYER.getValue());
			layerList.add(layerNode);
			List<TreeNodeVo> tableNodeList = tableList.stream().filter(
					table -> table.getTableName().startsWith(layer.getTablePrefix()) && !DataHouseLayer.OTHER.equals(layer)
							|| DataHouseLayer.OTHER.equals(layer)
							&& !table.getTableName().startsWith(DataHouseLayer.ODS.getTablePrefix())
							&& !table.getTableName().startsWith(DataHouseLayer.DIM.getTablePrefix())
							&& !table.getTableName().startsWith(DataHouseLayer.DWD.getTablePrefix())
							&& !table.getTableName().startsWith(DataHouseLayer.DWS.getTablePrefix())
							&& !table.getTableName().startsWith(DataHouseLayer.ADS.getTablePrefix())).map(table -> {
				TreeNodeVo nodeVo = new TreeNodeVo();
				nodeVo.setIfLeaf(YesOrNo.NO.getValue());
				nodeVo.setName(table.getTableName());
				nodeVo.setLabel(table.getTableName());
				nodeVo.setDescription(table.getRemarks());
				nodeVo.setType(MiddleTreeNodeType.TABLE.getValue());
				return nodeVo;
			}).collect(Collectors.toList());
			layerNode.setChildren(tableNodeList);
		}
		return nodeList;
	}

	@Override
	public List<ColumnDescriptionVo> middleDbClumnInfo(String tableName) {
		DataDatabaseEntity entity = buildMiddleEntity();
		return getColumnDescriptionVos(tableName, entity);
	}

	@Override
	public SqlGenerationVo getMiddleDbSqlGeneration(String tableName, String tableRemarks) {
		DataDatabaseEntity entity = buildMiddleEntity();
		return getSqlGenerationVo(tableName, tableRemarks, entity);
	}

	/**
	 * 构建中间库的entity
	 *
	 * @return
	 */
	private DataDatabaseEntity buildMiddleEntity() {
		DataDatabaseEntity entity = new DataDatabaseEntity();
		DataProjectCacheBean project = getProject();
		entity.setDatabaseType(ProductTypeEnum.MYSQL.getIndex());
		entity.setDatabaseName(project.getDbName());
		entity.setJdbcUrl(project.getDbUrl());
		entity.setUserName(project.getDbUsername());
		entity.setPassword(project.getDbPassword());
		return entity;
	}

}
