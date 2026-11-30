package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ProjectRepositoryTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private SecretKey key()throws Exception{KeyGenerator generator=KeyGenerator.getInstance("AES");generator.init(256);return generator.generateKey();}
    private List<Exchange> entries(){Exchange e=new Exchange();e.url="https://fixture.invalid/secret";e.method="POST";e.requestHeaders="POST / HTTP/1.1\r\nAuthorization: Bearer sensitive-token";e.requestBody=new byte[]{0,1,(byte)255};e.responseBody=new byte[]{2,3};e.status=200;e.truncated=true;e.timeMillis=123;return List.of(e);}
    @Test public void encryptedRoundTripMetadataAndExplicitOperations()throws Exception{
        File directory=temporary.newFolder();SecretKey key=key();ProjectRepository repository=new ProjectRepository(directory,()->key);
        ProjectSnapshot p=repository.create("Example",entries(),List.of(new ProjectSnapshot.Draft("Tab","https://fixture.invalid/","GET / HTTP/1.1\r\n\r\n","AUTO")));
        byte[] encoded=Files.readAllBytes(new File(directory,p.id+".sprig").toPath());assertFalse(new String(encoded,java.nio.charset.StandardCharsets.ISO_8859_1).contains("sensitive-token"));
        ProjectSnapshot loaded=new ProjectRepository(directory,()->key).load(p.id);assertEquals("Example",loaded.name);assertArrayEquals(entries().get(0).requestBody,loaded.exchanges.get(0).requestBody);assertTrue(loaded.exchanges.get(0).truncated);assertEquals(123,loaded.exchanges.get(0).timeMillis);assertEquals(1,loaded.drafts.size());
        repository.rename(p.id,"Renamed");repository.archive(p.id,true);assertEquals("Renamed",repository.list().get(0).name);assertTrue(repository.list().get(0).archived);repository.archive(p.id,false);assertFalse(repository.load(p.id).archived);
        repository.delete(p.id);assertTrue(repository.list().isEmpty());
    }
    @Test public void tamperWrongKeyAndRenamedFileAreRejectedWithoutChangingBytes()throws Exception{
        File dir=temporary.newFolder();SecretKey key=key();ProjectRepository r=new ProjectRepository(dir,()->key);ProjectSnapshot p=r.create("A",entries(),List.of());File file=new File(dir,p.id+".sprig");byte[] original=Files.readAllBytes(file.toPath());
        SecretKey other=key();try{new ProjectRepository(dir,()->other).load(p.id);fail();}catch(IOException expected){}assertArrayEquals(original,Files.readAllBytes(file.toPath()));
        byte[] corrupt=original.clone();corrupt[corrupt.length-1]^=1;Files.write(file.toPath(),corrupt);try{r.load(p.id);fail();}catch(IOException expected){}assertArrayEquals(corrupt,Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(),original);String alternate=UUID.randomUUID().toString();Files.move(file.toPath(),new File(dir,alternate+".sprig").toPath());try{r.load(alternate);fail();}catch(IOException expected){}
    }
    @Test public void failedOversizedReplacePreservesPriorSnapshotAndTemporaryWriteCleanup()throws Exception{
        File dir=temporary.newFolder();SecretKey key=key();ProjectRepository r=new ProjectRepository(dir,()->key);ProjectSnapshot p=r.create("A",entries(),List.of());byte[] before=Files.readAllBytes(new File(dir,p.id+".sprig").toPath());
        Exchange huge=new Exchange();huge.requestBody=new byte[512*1024+1];try{r.save(new ProjectSnapshot(p.id,"bad",false,0,List.of(huge),List.of()));fail();}catch(IOException expected){}
        assertArrayEquals(before,Files.readAllBytes(new File(dir,p.id+".sprig").toPath()));
        File stale=new File(dir,p.id+".pending");Files.write(stale.toPath(),new byte[]{3});r.list();assertFalse(stale.exists());assertEquals("A",r.load(p.id).name);
    }
    @Test public void countQuotaAndPathTraversalRejected()throws Exception{
        SecretKey key=key();ProjectRepository r=new ProjectRepository(temporary.newFolder(),()->key);for(int i=0;i<ProjectRepository.MAX_PROJECTS;i++)r.create("p"+i,List.of(),List.of());
        try{r.create("overflow",List.of(),List.of());fail();}catch(IOException expected){}
        try{r.delete("../outside");fail();}catch(IOException expected){}assertEquals(ProjectRepository.MAX_PROJECTS,r.list().size());
    }
    @Test public void corruptedSnapshotDoesNotHideHealthyProjectsAndIsDeletedOnlyExplicitly()throws Exception{
        File dir=temporary.newFolder();SecretKey key=key();ProjectRepository r=new ProjectRepository(dir,()->key);ProjectSnapshot healthy=r.create("healthy",entries(),List.of()),damaged=r.create("damaged",entries(),List.of());File bad=new File(dir,damaged.id+".sprig");byte[] corrupted=Files.readAllBytes(bad.toPath());corrupted[corrupted.length-1]^=1;Files.write(bad.toPath(),corrupted);
        List<ProjectRepository.Info> listed=r.list();assertEquals(2,listed.size());assertTrue(listed.stream().anyMatch(info->info.id.equals(healthy.id)&&info.readable&&info.name.equals("healthy")));assertTrue(listed.stream().anyMatch(info->info.id.equals(damaged.id)&&!info.readable&&info.name.isEmpty()));assertArrayEquals(corrupted,Files.readAllBytes(bad.toPath()));
        r.delete(damaged.id);assertEquals(1,r.list().size());assertEquals("healthy",r.load(healthy.id).name);assertFalse(bad.exists());
        File unknown=new File(dir,"unknown.sprig");Files.write(unknown.toPath(),new byte[]{1,2});try{r.list();fail("Unknown filename must be reported explicitly");}catch(IOException expected){}assertTrue(unknown.isFile());unknown.delete();File unknownPending=new File(dir,"unknown.pending");Files.write(unknownPending.toPath(),new byte[]{4});try{r.list();fail("Unknown pending filename must be reported");}catch(IOException expected){}assertTrue(unknownPending.isFile());
    }
    @Test public void codecRejectsFutureSchemaTruncationAndOversizedFields()throws Exception{
        ProjectSnapshot p=new ProjectSnapshot(UUID.randomUUID().toString(),"A",false,0,entries(),List.of());byte[] bytes=ProjectCodec.encode(p);bytes[7]=2;try{ProjectCodec.decode(bytes);fail();}catch(IOException expected){}
        try{ProjectCodec.decode(new byte[]{0,1});fail();}catch(IOException expected){}
        Exchange e=new Exchange();e.url="a".repeat(16*1024+1);try{ProjectCodec.encode(new ProjectSnapshot(p.id,"A",false,0,List.of(e),List.of()));fail();}catch(IOException expected){}
    }
}
