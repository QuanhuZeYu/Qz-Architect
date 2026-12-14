package club.heiqi.qz_architect.core.model;

/** 在消费它的格位或点上取值，索引从零起，与实际查询顺序无关。 */
@FunctionalInterface
public interface ModelField {

    double value(int x, int y, int z, long index);
}
