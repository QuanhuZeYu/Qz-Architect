package club.heiqi.qz_architect.platform.forge.instance;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

/** 本次服务器运行的收尾标记，不记录动作，也不代替实例最终快照的运行身份匹配。 */
public final class InstanceRunMarker {
    private static final int MAGIC=0x515A5231;
    public static final class State {
        public final UUID run;public final boolean clean;
        private State(UUID run,boolean clean){this.run=run;this.clean=clean;}
    }
    private final Path directory,file;
    public InstanceRunMarker(Path root){directory=Objects.requireNonNull(root);file=root.resolve("server-run.dat");}
    public State read()throws IOException{
        java.io.InputStream bytes;
        try{bytes=Files.newInputStream(file);}catch(NoSuchFileException absent){return null;}
        try(CheckedInputStream checked=new CheckedInputStream(bytes,new CRC32());DataInputStream in=new DataInputStream(checked)){
            if(in.readInt()!=MAGIC)throw new IOException("不支持的服务器运行标记");
            UUID run=new UUID(in.readLong(),in.readLong());int state=in.readUnsignedByte();
            if(state>1)throw new IOException("非法服务器运行状态");
            long actual=checked.getChecksum().getValue();
            if(in.readLong()!=actual||in.read()!=-1)throw new IOException("服务器运行标记校验失败");
            return new State(run,state==1);
        }
    }
    public void active(UUID run)throws IOException{write(Objects.requireNonNull(run),false);}
    public void clean(UUID run)throws IOException{
        State current=read();
        if(current==null||!current.run.equals(run))throw new IOException("不能以其他运行身份标记正常停机");
        write(run,true);
    }
    private void write(UUID run,boolean clean)throws IOException{
        Files.createDirectories(directory);Path temporary=directory.resolve("server-run-"+UUID.randomUUID()+".tmp");IOException failure=null;
        try{
            try(FileOutputStream bytes=new FileOutputStream(temporary.toFile());CheckedOutputStream checked=new CheckedOutputStream(bytes,new CRC32());DataOutputStream out=new DataOutputStream(checked)){
                out.writeInt(MAGIC);out.writeLong(run.getMostSignificantBits());out.writeLong(run.getLeastSignificantBits());out.writeByte(clean?1:0);
                long checksum=checked.getChecksum().getValue();out.writeLong(checksum);out.flush();bytes.getFD().sync();
            }
            Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }catch(IOException error){failure=error;throw error;}
        finally{try{Files.deleteIfExists(temporary);}catch(IOException cleanup){if(failure!=null)failure.addSuppressed(cleanup);else throw cleanup;}}
    }
}
