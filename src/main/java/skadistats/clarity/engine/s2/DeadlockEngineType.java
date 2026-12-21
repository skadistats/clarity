package skadistats.clarity.engine.s2;

import skadistats.clarity.protobuf.GeneratedMessage;
import skadistats.clarity.engine.AbstractProtobufDemoEngineType;
import skadistats.clarity.engine.DeletionList;
import skadistats.clarity.engine.PacketInstanceReader;
import skadistats.clarity.io.FieldReader;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.io.s2.S2FieldReader;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.model.s2.S2FieldPathType;
import skadistats.clarity.wire.deadlock.proto.EmbeddedPackets;
import skadistats.clarity.wire.shared.demo.proto.Demo;
import skadistats.clarity.wire.shared.demo.proto.DemoNetMessages;

import java.util.regex.Pattern;

public class DeadlockEngineType extends AbstractProtobufDemoEngineType {

    public DeadlockEngineType(EngineId id, PacketInstanceReader<Demo.CDemoFileHeader> packetInstanceReader, Demo.CDemoFileHeader header, int infoOffset) {
        super(
                id,
                packetInstanceReader,
                header,
                infoOffset,
                false, // CDemoSendTables is container
                14,
                17
        );
    }

    @Override
    protected Integer determineGameVersion(DemoNetMessages.CSVCMsg_ServerInfo serverInfo) {
        var matcher = Pattern.compile("citadel_v(\\d+)").matcher(serverInfo.getGameDir());
        if (!matcher.find()) {
            return null;
        }
        return Integer.parseInt(matcher.group(1));
    }

    @Override
    public Class<? extends GeneratedMessage> embeddedPacketClassForKind(int kind) {
        return EmbeddedPackets.classForKind(kind);
    }

    @Override
    public Class<? extends GeneratedMessage> userMessagePacketClassForKind(int kind) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isUserMessage(Class<? extends GeneratedMessage> clazz) {
        return false;
    }
    @Override
    public FieldReader getNewFieldReader() {
        return new S2FieldReader(S2FieldPathType.LONG);
    }


    @Override
    public FieldReader getNewFieldReader(S2FieldPathType pathType) {
        return new S2FieldReader(pathType);
    }

    @Override
    public int readEmbeddedKind(BitStream bs) {
        return bs.readUBitVar();
    }

    @Override
    public int readDeletions(BitStream bs, int[] deletions) {
        return DeletionList.readCounted(bs, deletions);
    }

}
